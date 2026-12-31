package catalog

import (
	"cmp"
	"slices"
	"strings"

	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

// relaxOrder is the order choices are dropped in when nothing fits them all:
// the ones people mind least first. A person's access, the audience, the time
// limit and dismissed titles are not here, because they are never dropped.
var relaxOrder = []string{"decade", "min_rating", "hide_recent", "mood", "genre", "unfinished", "seen", "kind"}

// Points a title scores. A rating is worth up to 40 (8 a point above 5), a
// mood 20 for each genre that suits it, and being alike something the caller
// finished up to 36 (alikeCTE's score, 6 each, up to 6).
const (
	ptsRating      = 8
	ptsMood        = 20
	ptsMoodAlso    = 8
	ptsMoodNot     = -25
	ptsAudience    = 8
	ptsAlike       = 6
	maxAlike       = 6
	ptsNextOne     = 20 // the next film of a series, or a show, already started
	ptsOutOfOrder  = -20
	ptsSeen        = -40
	ptsUnknown     = -6 // for each of genres, rating and running time not known
	shuffleSpread  = 24
	surpriseSpread = 100
)

// picker makes one request's picks.
type picker struct {
	q    *homeQuery // its condition is everyone's: caller and participants
	want PicksQuery
	all  []*pickTitle
	// titles are those of all within the limits that are never dropped, best
	// first. What they point to is the shared cache, and only read.
	titles   []*pickTitle
	series   map[int64][]*pickTitle // each film series in its own order
	past     pickHistory
	likeness map[int64]likeness
	anchors  []int64
	shown    filmSet // already shown: PicksQuery.Exclude
	opened   map[int64]opening
}

type pickTitle struct {
	*corpusItem
	genres []string // plainGenres
	points int
}

// opening is what checking one title against the database found.
type opening struct {
	ok bool
	// The title's rating and running time now: the cache may be older.
	rating    string
	runtimeMs int64
	ep        *nextEpisode // a show's
}

type nextEpisode struct {
	id        int64
	played    bool
	first     bool // numbered S01E01
	rating    string
	runtimeMs int64
}

// asked are the choices the request makes that may be dropped, in relaxOrder.
func (w *PicksQuery) asked() []string {
	set := map[string]bool{"decade": w.Decade != 0, "min_rating": w.MinRating > 0, "hide_recent": w.HideRecent,
		"mood": w.Mood != "" && w.Mood != "surprise", "genre": w.Genre != "", "unfinished": w.Unfinished,
		"seen": w.Seen != "", "kind": w.Kind != ""}
	return slices.DeleteFunc(slices.Clone(relaxOrder), func(c string) bool { return !set[c] })
}

// underLimit: a running time that is not known is not under any limit.
func (p *picker) underLimit(ms int64) bool {
	return p.want.MaxMinutes == 0 || (ms > 0 && ms < int64(p.want.MaxMinutes)*60_000)
}

// allowed are the limits that are never dropped, as far as the cached facts
// can tell: it saves opening titles that cannot be picked. fits holds them
// again to what the database says now.
func (p *picker) allowed(t *pickTitle) bool {
	rank := policy.ContentRatingRank(t.contentRating)
	switch p.want.Audience {
	case "kids":
		if rank < 0 || rank > policy.ContentRatingRank(kidsCeiling) {
			return false
		}
	case "family":
		if rank > familyTier {
			return false
		}
	}
	// A show's length here is its shortest episode's; the one to play decides.
	return (t.kind == "show" || p.underLimit(t.runtimeMs)) && !p.past.dismissed.has(t.film)
}

// matches reports whether a title fits the choices not dropped, by the cached
// facts and the caller's own history. A show's episode is checked by fits.
func (p *picker) matches(t *pickTitle, dropped map[string]bool) bool {
	w := &p.want
	movie := t.kind == "movie"
	on := func(choice string, asked bool) bool { return asked && !dropped[choice] }
	switch {
	case on("kind", w.Kind != "") && movie != (w.Kind == "movie"),
		on("decade", w.Decade != 0) && int(t.film.year.Int64)/10*10 != w.Decade,
		on("min_rating", w.MinRating > 0) && t.score < w.MinRating,
		on("genre", w.Genre != "") && !hasGenre(t.genres, w.Genre),
		on("mood", w.Mood != "") && !p.suitsMood(t),
		on("hide_recent", w.HideRecent) && p.past.recent.has(t.film),
		on("seen", w.Seen == "unwatched") && movie && p.past.touched.has(t.film),
		on("seen", w.Seen == "again") && movie && !p.past.finished.has(t.film):
		return false
	}
	if on("unfinished", w.Unfinished) {
		if movie {
			return p.past.series[t.series] && !p.past.finished.has(t.film)
		}
		return p.started(t)
	}
	return true
}

// started: the caller has watched some of this copy of the show, which is the
// one Play goes on with.
func (p *picker) started(t *pickTitle) bool {
	_, ok := p.past.shows[t.id]
	return ok
}

func (p *picker) suitsMood(t *pickTitle) bool {
	switch p.want.Mood {
	case "nostalgic":
		return p.isNostalgic(t)
	case "", "surprise":
		return true
	}
	return len(shared(t.genres, moods[p.want.Mood].fits)) > 0
}

func (p *picker) isNostalgic(t *pickTitle) bool {
	y := int(t.film.year.Int64)
	return y > 0 && y <= p.q.today.Year()-nostalgicYears
}

// fits is the last check, on an opened title: everyone may see it, and what
// would play (for a show, the caller's next episode) keeps to the limits and
// the choices.
func (p *picker) fits(t *pickTitle, dropped map[string]bool) bool {
	o := p.opened[t.id]
	if !o.ok {
		return false
	}
	w := &p.want
	if w.Audience == "family" && policy.ContentRatingRank(o.rating) > familyTier {
		return false
	}
	unfinished := w.Unfinished && !dropped["unfinished"]
	if t.kind == "movie" {
		return p.underLimit(o.runtimeMs) && (!unfinished || p.isNextFilm(t))
	}
	if o.ep == nil || !p.underLimit(o.ep.runtimeMs) {
		return false
	}
	// Of a show's copies, only the one watched last, among those everyone here
	// may open.
	if slices.ContainsFunc(p.laterCopies(t), func(id int64) bool { return p.opened[id].ep != nil }) {
		return false
	}
	if w.Audience == "family" && policy.ContentRatingRank(o.ep.rating) > familyTier {
		return false
	}
	if w.Seen != "" && !dropped["seen"] && o.ep.played != (w.Seen == "again") {
		return false
	}
	return !unfinished || !o.ep.played
}

// before are the films of a title's series that come before it and that the
// caller has not finished.
func (p *picker) before(t *pickTitle) []*pickTitle {
	var out []*pickTitle
	var self filmSet
	self.add(t.film)
	for _, f := range p.series[t.series] {
		if f.id == t.id {
			break
		}
		if !p.past.finished.has(f.film) && !self.has(f.film) {
			out = append(out, f)
		}
	}
	return out
}

// isNextFilm: the caller has finished a film of this series, and this is the
// first of the rest that everyone here may see. The films before it must have
// been opened.
func (p *picker) isNextFilm(t *pickTitle) bool {
	return p.past.series[t.series] && !p.past.finished.has(t.film) &&
		!slices.ContainsFunc(p.before(t), func(f *pickTitle) bool { return p.opened[f.id].ok })
}

// score adds up a title's points. Everything counted is a fact about the title
// or the caller's own history; the shuffle only orders near equals.
func (p *picker) score(t *pickTitle) int {
	n := ptsUnknown * t.unknowns()
	if t.score > 0 {
		n += int((t.score - 5) * ptsRating)
	}
	rule := moods[p.want.Mood]
	n += ptsMood*len(shared(t.genres, rule.fits)) + ptsMoodAlso*len(shared(t.genres, rule.also)) + ptsMoodNot*len(shared(t.genres, rule.not))
	n += ptsAudience * len(shared(t.genres, audiences[p.want.Audience]))
	n += ptsAlike * min(p.likeness[t.id].score, maxAlike)
	switch {
	case t.kind == "show":
		if p.started(t) {
			n += ptsNextOne
		}
	case p.past.finished.has(t.film):
		if p.want.Seen != "again" {
			n += ptsSeen
		}
	case len(p.before(t)) > 0:
		n += ptsOutOfOrder
	case p.past.series[t.series]:
		n += ptsNextOne
	}
	spread := uint64(shuffleSpread)
	if p.want.Mood == "surprise" {
		spread = surpriseSpread
	}
	return n + int(mix(uint64(*p.want.Seed), uint64(t.id))%spread) //nolint:gosec // bits, not amounts
}

// unknowns is how many of the facts picks go by are missing for a title.
func (t *pickTitle) unknowns() int {
	n := 0
	for _, missing := range []bool{len(t.genres) == 0, t.score == 0, t.runtimeMs == 0} {
		if missing {
			n++
		}
	}
	return n
}

// mix is SplitMix64's step: a shuffle that is the same on every machine.
func mix(seed, id uint64) uint64 {
	z := seed*0x9e3779b97f4a7c15 + id*0xd1342543de82ef95
	z = (z ^ (z >> 30)) * 0xbf58476d1ce4e5b9
	z = (z ^ (z >> 27)) * 0x94d049bb133111eb
	return z ^ (z >> 31)
}

// rank leaves out what may never be picked and sorts the rest, best first.
func (p *picker) rank() {
	p.titles = nil
	for _, t := range p.all {
		if p.allowed(t) {
			t.points = p.score(t)
			p.titles = append(p.titles, t)
		}
	}
	slices.SortFunc(p.titles, func(a, b *pickTitle) int {
		return cmp.Or(cmp.Compare(b.points, a.points), cmp.Compare(a.id, b.id))
	})
}

// find is the best n titles that fit, leaving out skip and every copy of a
// title already chosen, and whether there are more. Titles are checked against
// the database a few at a time, best first, until there are enough. Two films
// of one series are not offered together while anything else fits.
func (p *picker) find(dropped map[string]bool, skip filmSet, n int) (chosen []*pickTitle, more bool, err error) {
	var candidates []*pickTitle
	for _, t := range p.titles {
		if !skip.has(t.film) && p.matches(t, dropped) {
			candidates = append(candidates, t)
		}
	}
	var taken filmSet
	var held []*pickTitle
	inSeries := map[int64]bool{}
	take := func(t *pickTitle) {
		taken.add(t.film)
		inSeries[t.series] = t.series != 0
		chosen = append(chosen, t)
	}
	for at, size := 0, 4*n; at < len(candidates); at, size = at+size, min(size*2, 200) {
		batch := candidates[at:min(at+size, len(candidates))]
		if err := p.open(batch); err != nil {
			return nil, false, err
		}
		for _, t := range batch {
			switch {
			case taken.has(t.film) || !p.fits(t, dropped):
			case len(chosen) == n:
				return chosen, true, nil
			case inSeries[t.series]:
				held = append(held, t)
			default:
				take(t)
			}
		}
	}
	for _, t := range held {
		switch {
		case taken.has(t.film):
		case len(chosen) == n:
			return chosen, true, nil
		default:
			take(t)
		}
	}
	return chosen, false, nil
}

// still is which of ids, titles picked before, may be shown now, in the order
// given. Only what is never dropped counts: everyone's access, the audience,
// the time limit and dismissed titles. A film somebody has begun since is still
// the one they chose.
func (p *picker) still(ids []int64) ([]*pickTitle, error) {
	var asked, out []*pickTitle
	for _, t := range p.titles {
		if slices.Contains(ids, t.id) {
			asked = append(asked, t)
		}
	}
	if err := p.open(asked); err != nil {
		return nil, err
	}
	dropped := map[string]bool{}
	for _, choice := range relaxOrder {
		dropped[choice] = true
	}
	for _, t := range asked {
		if p.fits(t, dropped) {
			out = append(out, t)
		}
	}
	slices.SortFunc(out, func(a, b *pickTitle) int { return cmp.Compare(slices.Index(ids, a.id), slices.Index(ids, b.id)) })
	return out, nil
}

// any reports whether anything fits, shown already or not: which choices are
// dropped must not change from one press of "show me others" to the next.
func (p *picker) any(dropped map[string]bool) (bool, error) {
	found, _, err := p.find(dropped, filmSet{}, 1)
	return len(found) > 0, err
}

// relax finds the choices to drop so that something fits: in relaxOrder until
// something does, then each one that turns out not to be in the way is put
// back. ok is false when nothing fits even so.
func (p *picker) relax() (dropped map[string]bool, ok bool, err error) {
	dropped = map[string]bool{}
	if ok, err = p.any(dropped); ok || err != nil {
		return dropped, ok, err
	}
	asked := p.want.asked()
	for _, choice := range asked {
		dropped[choice] = true
		if ok, err = p.any(dropped); ok || err != nil {
			break
		}
	}
	if !ok || err != nil {
		return dropped, false, err
	}
	for _, choice := range asked {
		if !dropped[choice] || len(dropped) == 1 {
			continue
		}
		delete(dropped, choice)
		fits, err := p.any(dropped)
		if err != nil {
			return nil, false, err
		}
		if !fits {
			dropped[choice] = true
		}
	}
	return dropped, true, nil
}

// seriesOrder is a film series' own order, the one its collection and Continue
// Watching's next films use.
func seriesOrder(a, b *pickTitle) int {
	year := func(t *pickTitle) int64 {
		if t.film.year.Valid {
			return t.film.year.Int64
		}
		return 9999
	}
	return cmp.Or(cmp.Compare(year(a), year(b)), cmp.Compare(a.premiere, b.premiere),
		strings.Compare(a.film.title, b.film.title), cmp.Compare(a.id, b.id))
}
