package catalog

import (
	"context"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

// recentlyWatched is how long "hide recently watched" leaves a title out.
const recentlyWatched = 30 * 24 * time.Hour

// pickHistory is what the caller, and only the caller, has watched and
// dismissed. Each set answers for any copy of a title.
type pickHistory struct {
	finished  filmSet // movies
	touched   filmSet // started or finished
	recent    filmSet
	dismissed filmSet
	series    map[int64]bool // film series with a finished film
	shows     map[int64]showPast
}

// showPast is one copy of a show the caller has watched some of, and when last.
type showPast struct {
	film filmID
	at   int64
}

// itemFilm is an item and the title it is a copy of.
type itemFilm struct {
	id   int64
	film filmID
}

// likeness is a title's best alikeCTE score, and the title it is with: one the
// caller finished lately.
type likeness struct {
	score    int
	anchor   int64
	title    string
	inSeries bool // from the anchor's film series
}

// pickTitles are the movies and shows in libraries all of pols may open.
func (c *Catalog) pickTitles(q *homeQuery, pols []policy.Policy) ([]corpusItem, error) {
	c.seasonCache.mu.Lock()
	err := c.seasonCache.fresh(q, picksCorpusAge)
	corpus := c.seasonCache.corpus
	c.seasonCache.mu.Unlock()
	if err != nil {
		return nil, err
	}
	var out []corpusItem
	for _, t := range corpus {
		if !slices.ContainsFunc(pols, func(p policy.Policy) bool { return !p.CanSeeLibrary(t.lib) }) {
			out = append(out, t)
		}
	}
	return out, nil
}

// newPicker reads everything a request's ranking needs: the cached titles, and
// the caller's own history and tastes.
func (c *Catalog) newPicker(ctx context.Context, pol policy.Policy, userID int64, others []policy.Policy, want PicksQuery) (*picker, error) {
	q := c.newHomeQuery(ctx, pol, userID, want.Limit)
	for _, o := range others {
		cond, args := o.ItemCond("i")
		q.cond += " AND " + cond
		q.args = append(slices.Clip(q.args), args...)
	}
	corpus, err := c.pickTitles(q, append([]policy.Policy{pol}, others...))
	if err != nil {
		return nil, err
	}
	shown := map[int64]bool{}
	for _, id := range want.Exclude {
		shown[id] = true
	}
	p := &picker{q: q, want: want, series: map[int64][]*pickTitle{}, likeness: map[int64]likeness{}, opened: map[int64]opening{}}
	for i := range corpus {
		t := &pickTitle{corpusItem: &corpus[i], genres: plainGenres(corpus[i].genres)}
		p.all = append(p.all, t)
		if t.series != 0 && t.kind == "movie" {
			p.series[t.series] = append(p.series[t.series], t)
		}
		if shown[t.id] {
			p.shown.add(t.film)
		}
	}
	for _, films := range p.series {
		slices.SortFunc(films, seriesOrder)
	}
	if p.past, err = q.pickHistory(); err != nil {
		return nil, err
	}
	if err := p.loadLikeness(); err != nil {
		return nil, err
	}
	p.rank()
	return p, nil
}

// pickHistory reads the caller's own watch state, plays and dismissed titles.
func (q *homeQuery) pickHistory() (pickHistory, error) {
	h := pickHistory{series: map[int64]bool{}, shows: map[int64]showPast{}}
	// A played row's updated_at counts too: marking a title watched changes
	// nothing else, and last_played_at may be when it was paused, long before.
	rows, err := q.c.DB.QueryContext(q.ctx, `WITH past AS (
			SELECT item_id, played, MAX(COALESCE(last_played_at, 0), played * updated_at) AS at FROM watch_state
				WHERE user_id = ? AND (played = 1 OR position_ms > 0 OR play_count > 0)
			UNION ALL
			SELECT item_id, 0, MAX(started_at) FROM playback_sessions
				WHERE user_id = ? AND played_ms > 0 AND item_id IS NOT NULL GROUP BY item_id)
		SELECT tp.id, tp.kind, tp.title, tp.year, tp.tmdb_id, COALESCE(tp.imdb_id, ''), COALESCE(tp.tmdb_collection_id, 0),
			MAX(past.played), MAX(past.at)
		FROM past JOIN items ti ON ti.id = past.item_id
			LEFT JOIN items se ON se.id = ti.parent_id AND ti.kind = 'episode'
			JOIN items tp ON tp.id = COALESCE(se.parent_id, ti.id)
		WHERE tp.kind IN ('movie', 'show') GROUP BY tp.id`, q.user, q.user)
	if err != nil {
		return h, err
	}
	cutoff := q.now.Add(-recentlyWatched).UnixMilli()
	err = each(rows, func() error {
		var f filmID
		var id, series, at int64
		var played bool
		if err := rows.Scan(&id, &f.kind, &f.title, &f.year, &f.tmdb, &f.imdb, &series, &played, &at); err != nil {
			return err
		}
		f.title = strings.ToLower(f.title)
		h.touched.add(f)
		if at >= cutoff {
			h.recent.add(f)
		}
		if f.kind == "show" {
			h.shows[id] = showPast{f, at}
		}
		if played && f.kind == "movie" {
			h.finished.add(f)
			if series != 0 {
				h.series[series] = true
			}
		}
		return nil
	})
	if err != nil {
		return h, err
	}
	dismissed, err := q.c.dismissedFilms(q.ctx, q.user)
	for _, d := range dismissed {
		h.dismissed.add(d.film)
	}
	return h, err
}

// dismissedFilms are the titles a person has dismissed, newest first.
func (c *Catalog) dismissedFilms(ctx context.Context, userID int64) ([]itemFilm, error) {
	rows, err := c.DB.QueryContext(ctx, `SELECT i.id, i.kind, i.title, i.year, i.tmdb_id, COALESCE(i.imdb_id, '')
		FROM picks_dismissed d JOIN items i ON i.id = d.item_id WHERE d.user_id = ? ORDER BY d.dismissed_at DESC, i.id`, userID)
	if err != nil {
		return nil, err
	}
	var out []itemFilm
	err = each(rows, func() error {
		var d itemFilm
		if err := rows.Scan(&d.id, &d.film.kind, &d.film.title, &d.film.year, &d.film.tmdb, &d.film.imdb); err != nil {
			return err
		}
		d.film.title = strings.ToLower(d.film.title)
		out = append(out, d)
		return nil
	})
	return out, err
}

// loadLikeness scores every title against those the caller finished most
// recently, as Because You Watched does. An anchor must be open to everyone
// here, so its title never shows to somebody who may not see it.
func (p *picker) loadLikeness() error {
	var err error
	if p.anchors, err = p.q.recentAnchors(); err != nil {
		return err
	}
	for _, id := range p.anchors {
		alike, err := p.q.c.alikeTo(p.q, id)
		if err != nil {
			return err
		}
		for other, s := range alike.scores {
			if s.points > p.likeness[other].score {
				p.likeness[other] = likeness{score: s.points, anchor: id, title: alike.title, inSeries: s.inSeries}
			}
		}
	}
	return nil
}

// alikeCache keeps alikeCTE's answer for a title: which others are like it
// does not depend on who asks. Each caller's policy is applied to the picks.
type alikeCache struct {
	mu sync.Mutex
	m  map[int64]alikeEntry
}

type alikeEntry struct {
	at     time.Time
	title  string
	scores map[int64]alikeScore
}

type alikeScore struct {
	points   int
	inSeries bool
}

// maxAlikeCache is how many titles' answers are kept: six for each of about
// thirty people.
const maxAlikeCache = 200

func (c *Catalog) alikeTo(q *homeQuery, id int64) (alikeEntry, error) {
	c.alikeCache.mu.Lock()
	e, ok := c.alikeCache.m[id]
	c.alikeCache.mu.Unlock()
	if ok && q.now.Sub(e.at) <= seasonCacheTTL && !q.now.Before(e.at) {
		return e, nil
	}
	e = alikeEntry{at: q.now, scores: map[int64]alikeScore{}}
	var kind string
	if err := c.DB.QueryRowContext(q.ctx, `SELECT title, kind FROM items WHERE id = ?`, id).Scan(&e.title, &kind); err != nil {
		return e, err
	}
	rows, err := c.DB.QueryContext(q.ctx, `WITH `+alikeCTE+` SELECT i.id, s.score, s.series FROM s JOIN items i ON i.id = s.id
		WHERE s.score >= `+strconv.Itoa(minAlikeScore)+` AND i.kind = ?`, id, id, id, kind)
	if err != nil {
		return e, err
	}
	err = each(rows, func() error {
		var other int64
		var s alikeScore
		if err := rows.Scan(&other, &s.points, &s.inSeries); err != nil {
			return err
		}
		e.scores[other] = s
		return nil
	})
	if err != nil {
		return e, err
	}
	c.alikeCache.mu.Lock()
	defer c.alikeCache.mu.Unlock()
	if c.alikeCache.m == nil || len(c.alikeCache.m) >= maxAlikeCache {
		c.alikeCache.m = map[int64]alikeEntry{}
	}
	c.alikeCache.m[id] = e
	return e, nil
}

// open checks titles against everyone's policy, and finds each show's next
// episode. The films before a next film, and the copies of a show watched more
// recently, are checked with it. What was opened before is not read again.
func (p *picker) open(titles []*pickTitle) error {
	var ids []int64
	add := func(id int64) {
		if _, done := p.opened[id]; !done {
			p.opened[id] = opening{}
			ids = append(ids, id)
		}
	}
	for _, t := range titles {
		add(t.id)
		for _, id := range p.laterCopies(t) {
			add(id)
		}
		if p.past.series[t.series] {
			for _, f := range p.before(t) {
				add(f.id)
			}
		}
	}
	if len(ids) == 0 {
		return nil
	}
	loan, largs := p.q.pol.LoanCond("i")
	rows, err := p.q.c.DB.QueryContext(p.q.ctx, `SELECT i.id, i.kind, COALESCE(i.content_rating, ''),
			MAX(COALESCE(i.runtime_ms, 0), COALESCE((SELECT MAX(v.duration_ms) FROM media_versions v WHERE v.item_id = i.id AND v.missing_since IS NULL), 0))
		FROM items i WHERE i.id IN (`+placeholders(len(ids))+`) AND `+p.q.cond+` AND `+loan,
		append(append(int64Args(ids), p.q.args...), largs...)...)
	if err != nil {
		return err
	}
	var shows []int64
	err = each(rows, func() error {
		var id int64
		var kind string
		o := opening{ok: true}
		if err := rows.Scan(&id, &kind, &o.rating, &o.runtimeMs); err != nil {
			return err
		}
		p.opened[id] = o
		if kind == "show" {
			shows = append(shows, id)
		}
		return nil
	})
	if err != nil || len(shows) == 0 {
		return err
	}
	return p.nextEpisodes(shows)
}

// nextEpisodes finds, for each show, the episode Play would start for the
// caller (NextEpisode) among the ones everyone here may see.
func (p *picker) nextEpisodes(shows []int64) error {
	// everyone's condition is on the alias i, so the episode is i here. CROSS
	// JOIN starts from the shows, as in followingSQL.
	rows, err := p.q.c.DB.QueryContext(p.q.ctx, `SELECT s.parent_id, i.id, COALESCE(s.season_number = 1 AND i.episode_number = 1, 0), COALESCE(w.played, 0),
			COALESCE(w.position_ms, 0), COALESCE(w.last_played_at, 0), COALESCE(i.content_rating, ''),
			MAX(COALESCE(i.runtime_ms, 0), COALESCE((SELECT MAX(v.duration_ms) FROM media_versions v WHERE v.item_id = i.id AND v.missing_since IS NULL), 0))
		FROM items s CROSS JOIN items i ON i.parent_id = s.id LEFT JOIN watch_state w ON w.item_id = i.id AND w.user_id = ?
		WHERE s.parent_id IN (`+placeholders(len(shows))+`) AND s.kind = 'season' AND i.kind = 'episode' AND `+p.q.cond+`
		ORDER BY s.parent_id, s.season_number = 0, s.season_number, i.episode_number, i.id`,
		append(append([]any{p.q.user}, int64Args(shows)...), p.q.args...)...)
	if err != nil {
		return err
	}
	states := map[int64][]episodeState{}
	eps := map[int64]nextEpisode{}
	err = each(rows, func() error {
		var id int64
		var st episodeState
		var ep nextEpisode
		if err := rows.Scan(&id, &st.id, &ep.first, &st.played, &st.pos, &st.lastAt, &ep.rating, &ep.runtimeMs); err != nil {
			return err
		}
		// An episode's own rating that is not a known one, such as NR, is not
		// for kids. One with none of its own goes by its show's, which the
		// policy has checked.
		if own := strings.TrimSpace(ep.rating); p.want.Audience == "kids" && own != "" && policy.ContentRatingRank(own) < 0 {
			return nil
		}
		ep.id, ep.played = st.id, st.played
		states[id] = append(states[id], st)
		eps[st.id] = ep
		return nil
	})
	if err != nil {
		return err
	}
	for id, s := range states {
		ep := eps[pickNext(s)]
		o := p.opened[id]
		o.ep = &ep
		p.opened[id] = o
	}
	return nil
}

// laterCopies are the other copies of a show the caller has watched more
// recently than this one.
func (p *picker) laterCopies(t *pickTitle) []int64 {
	if t.kind != "show" || !p.past.touched.has(t.film) {
		return nil
	}
	var self filmSet
	self.add(t.film)
	var out []int64
	mine := p.past.shows[t.id].at
	for id, s := range p.past.shows {
		if id != t.id && self.has(s.film) && (s.at > mine || s.at == mine && id < t.id) {
			out = append(out, id)
		}
	}
	return out
}

// load turns chosen titles into picks, with their reasons.
func (p *picker) load(chosen []*pickTitle) ([]Pick, error) {
	var ids, tops []int64
	for _, t := range chosen {
		tops = append(tops, t.id)
		ids = append(ids, t.id)
		if ep := p.opened[t.id].ep; ep != nil {
			ids = append(ids, ep.id)
		}
	}
	sums, err := p.q.c.Summaries(p.q.ctx, p.q.pol, p.q.user, ids)
	if err != nil {
		return nil, err
	}
	byID := map[int64]*ItemSummary{}
	for i := range sums {
		byID[sums[i].ID] = &sums[i]
	}
	plots, err := p.overviews(tops)
	if err != nil {
		return nil, err
	}
	common, err := p.inCommon(tops)
	if err != nil {
		return nil, err
	}
	out := []Pick{}
	for _, t := range chosen {
		pick := Pick{Overview: plots[t.id], Genres: append([]string{}, t.genres...),
			Confidence: []string{"high", "medium", "low", "low"}[t.unknowns()], Reasons: p.reasons(t, common[t.id])}
		item := byID[t.id]
		if ep := p.opened[t.id].ep; ep != nil {
			if pick.Episode = byID[ep.id]; pick.Episode == nil {
				continue // gone since it was opened
			}
		}
		if item == nil {
			continue
		}
		pick.Item = *item
		out = append(out, pick)
	}
	return out, nil
}

func (p *picker) overviews(ids []int64) (map[int64]string, error) {
	out := map[int64]string{}
	rows, err := p.q.c.DB.QueryContext(p.q.ctx, `SELECT id, COALESCE(overview, '') FROM items WHERE id IN (`+placeholders(len(ids))+`)`, int64Args(ids)...)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	for rows.Next() {
		var id int64
		var plot string
		if err := rows.Scan(&id, &plot); err != nil {
			return nil, err
		}
		out[id] = plot
	}
	return out, rows.Err()
}

// person is somebody a pick shares with the title it is like.
type person struct{ kind, name string }

// inCommon finds, for each pick, a director or else a lead actor it shares with
// the title it is like.
func (p *picker) inCommon(picks []int64) (map[int64]person, error) {
	out := map[int64]person{}
	if len(p.anchors) == 0 {
		return out, nil
	}
	rows, err := p.q.c.DB.QueryContext(p.q.ctx, `SELECT a.item_id, t.item_id, t.kind, t.value
		FROM item_tags a JOIN item_tags t ON t.kind = a.kind AND t.value = a.value
		WHERE a.item_id IN (`+placeholders(len(p.anchors))+`) AND t.item_id IN (`+placeholders(len(picks))+`)
			AND (a.kind = 'director' OR (a.kind = 'actor' AND a.position < 8 AND t.position < 8))
		ORDER BY a.kind DESC, a.position, t.value`, append(int64Args(p.anchors), int64Args(picks)...)...)
	if err != nil {
		return nil, err
	}
	return out, each(rows, func() error {
		var a, id int64
		var who person
		if err := rows.Scan(&a, &id, &who.kind, &who.name); err != nil {
			return err
		}
		if _, have := out[id]; !have && p.likeness[id].anchor == a {
			out[id] = who
		}
		return nil
	})
}
