package catalog

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"math/rand/v2"
	"slices"
	"strings"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

// Picks is "What should we watch?": a few titles to choose from, each with why
// it was picked, from what this server already knows. docs/RECOMMENDATIONS.md
// describes it for people; picks_engine.go chooses, picks_data.go reads the
// database, picks_moods.go says what suits a mood and picks_reasons.go words
// the answer.

// Limits on one request.
const (
	defaultPicks = 3
	maxPicks     = 12
	// MaxPicksExclude is how many titles "show me others" may leave out. Past
	// it the client starts again.
	MaxPicksExclude = 1000
)

// picksCorpusAge is how old the cached titles may be: a film added since shows
// up in picks within it. What a person may see is never cached.
const picksCorpusAge = 2 * time.Minute

// PicksQuery is what the person asked for. Every field is optional: the zero
// value asks for anything.
type PicksQuery struct {
	Mood     string `json:"mood"`
	Audience string `json:"audience"`
	// MaxMinutes is a hard limit: a pick is always shorter, 0 for any length.
	MaxMinutes int     `json:"max_minutes"`
	Kind       string  `json:"kind"` // "movie" or "episode"
	Genre      string  `json:"genre"`
	MinRating  float64 `json:"min_rating"`
	Decade     int     `json:"decade"` // 1990 for 1990 to 1999
	// Seen is "unwatched" for titles the caller has not watched, "again" for
	// ones they have finished.
	Seen       string `json:"seen"`
	HideRecent bool   `json:"hide_recent"`
	// Unfinished asks for the next film of a series, or episode of a show,
	// the caller has started.
	Unfinished bool `json:"unfinished"`
	// Seed makes an answer repeatable: the same request, seed and library give
	// the same picks. Nil asks for a new one.
	Seed *int64 `json:"seed"`
	// Exclude are the titles already shown, for "show me others".
	Exclude []int64 `json:"exclude"`
	Limit   int     `json:"limit"`
	// Only asks again about titles picked before, instead of for new ones: which
	// of them may still be shown, as they are now. Nil is not asking; an empty
	// list asks about none, and gets none.
	Only []int64 `json:"only"`
}

// ErrPicksQuery is a request that asks for something picks does not know.
var ErrPicksQuery = errors.New("not a choice")

func (w *PicksQuery) check() error {
	oneOf := func(name, v string, ok ...string) error {
		if v == "" || slices.Contains(ok, v) {
			return nil
		}
		return fmt.Errorf("%w: %s must be one of %s", ErrPicksQuery, name, strings.Join(ok, ", "))
	}
	for _, err := range []error{
		oneOf("mood", w.Mood, "funny", "relaxing", "exciting", "emotional", "suspenseful", "thought_provoking", "nostalgic", "surprise"),
		oneOf("audience", w.Audience, "solo", "two", "family", "friends", "kids"),
		oneOf("kind", w.Kind, "movie", "episode"),
		oneOf("seen", w.Seen, "unwatched", "again"),
	} {
		if err != nil {
			return err
		}
	}
	switch {
	case w.MaxMinutes < 0 || w.MaxMinutes > 24*60:
		return fmt.Errorf("%w: max_minutes must be 0 to 1440", ErrPicksQuery)
	case w.MinRating < 0 || w.MinRating > 10:
		return fmt.Errorf("%w: min_rating must be 0 to 10", ErrPicksQuery)
	case w.Decade != 0 && (w.Decade < 1870 || w.Decade > 2200 || w.Decade%10 != 0):
		return fmt.Errorf("%w: decade must be the first year of one, such as 1990", ErrPicksQuery)
	case len(w.Exclude) > MaxPicksExclude:
		return fmt.Errorf("%w: exclude holds at most %d titles", ErrPicksQuery, MaxPicksExclude)
	case len(w.Only) > maxPicks:
		return fmt.Errorf("%w: only holds at most %d titles", ErrPicksQuery, maxPicks)
	case w.Limit < 0 || w.Limit > maxPicks:
		return fmt.Errorf("%w: limit must be 1 to %d", ErrPicksQuery, maxPicks)
	}
	if w.Limit == 0 {
		w.Limit = defaultPicks
	}
	if w.Seed == nil {
		// Small enough for every client to hold exactly.
		seed := rand.Int64N(1 << 31) //nolint:gosec // a shuffle, not a secret
		w.Seed = &seed
	}
	return nil
}

// Picks is the answer.
type Picks struct {
	Seed  int64  `json:"seed"`
	Picks []Pick `json:"picks"`
	// Relaxed are the choices that had to be dropped to find anything, in the
	// order of relaxOrder.
	Relaxed []RelaxedChoice `json:"relaxed"`
	// More says that leaving these picks out too would still find others.
	More bool `json:"more"`
	// Restricted: picked for kids, for a family or for others too, by rules that
	// may be stricter than the caller's own. A client starts no trailer before
	// one of these picks and no episode after it unless somebody asks for it,
	// since what comes by itself goes by the caller's rules alone.
	Restricted bool `json:"restricted"`
	// Empty is why there are no picks: "ran_out" (all have been shown), "time",
	// "audience", "dismissed", "together", "nothing", or "gone" (none of Only
	// may be shown any more). Message says it.
	Empty   string `json:"empty,omitempty"`
	Message string `json:"message,omitempty"`
}

// Pick is one title to watch.
type Pick struct {
	Item ItemSummary `json:"item"`
	// Episode is what to play of a show: the caller's next episode.
	Episode *ItemSummary `json:"episode"`
	// ContentRating is that of what would play: the episode's own, else its
	// show's. Nil when neither is known.
	ContentRating *string      `json:"content_rating"`
	Overview      string       `json:"overview,omitempty"`
	Genres        []string     `json:"genres"`
	Reasons       []PickReason `json:"reasons"`
	// Confidence is "high", "medium" or "low", by how much of a title's
	// genres, rating and running time is known.
	Confidence string `json:"confidence"`
}

// PickReason is one fact that counted toward a pick.
type PickReason struct {
	Kind string `json:"kind"`
	Text string `json:"text"`
}

// RelaxedChoice is a choice that was dropped, and what to tell the person.
type RelaxedChoice struct {
	Choice string `json:"choice"`
	Text   string `json:"text"`
}

// Picks chooses titles for the caller, and for everyone in others: every pick,
// and the episode to play, passes each of their policies. Only the caller's
// own history and dismissed titles are ever read, so nothing about the answer
// depends on what anyone else has watched.
func (c *Catalog) Picks(ctx context.Context, pol policy.Policy, userID int64, others []policy.Policy, want PicksQuery) (Picks, error) {
	if err := want.check(); err != nil {
		return Picks{}, err
	}
	everyone := slices.Clone(others)
	if want.Audience == "kids" {
		kids, err := c.kidsPolicy(ctx, pol)
		if err != nil {
			return Picks{}, err
		}
		everyone = append(everyone, kids)
	}
	p, err := c.newPicker(ctx, pol, userID, everyone, want)
	if err != nil {
		return Picks{}, err
	}
	out := Picks{Seed: *want.Seed, Picks: []Pick{}, Relaxed: []RelaxedChoice{},
		Restricted: want.Audience == "kids" || want.Audience == "family" || len(others) > 0}
	if want.Only != nil {
		chosen, err := p.still(want.Only)
		if err != nil {
			return Picks{}, err
		}
		if out.Picks, err = p.load(chosen); len(out.Picks) == 0 {
			out.Empty = "gone"
			out.Message = emptyText(out.Empty, want)
		}
		return out, err
	}
	dropped, ok, err := p.relax()
	if err != nil {
		return Picks{}, err
	}
	if !ok {
		if out.Empty, err = p.whyEmpty(len(others) > 0); err != nil {
			return Picks{}, err
		}
		out.Message = emptyText(out.Empty, want)
		return out, nil
	}
	for _, choice := range relaxOrder {
		if dropped[choice] {
			out.Relaxed = append(out.Relaxed, RelaxedChoice{Choice: choice, Text: relaxedText(choice, want)})
		}
	}
	chosen, more, err := p.find(dropped, p.shown, want.Limit)
	if err != nil {
		return Picks{}, err
	}
	if len(chosen) == 0 {
		out.Empty = "ran_out"
		out.Message = emptyText(out.Empty, want)
		return out, nil
	}
	out.More = more
	out.Picks, err = p.load(chosen)
	return out, err
}

// kidsPolicy is the kids audience as one more person who must be able to open
// every pick: a kid's profile's rating ceiling, in the caller's libraries. A
// title with no known rating is not for kids, nor is an episode marked NR.
func (c *Catalog) kidsPolicy(ctx context.Context, pol policy.Policy) (policy.Policy, error) {
	kids := policy.Policy{LibraryIDs: pol.LibraryIDs, MaxContentRating: kidsCeiling, Kid: true}
	if !pol.IsAdmin {
		return kids, nil
	}
	var err error
	kids.LibraryIDs, err = c.queryIDs(ctx, `SELECT id FROM libraries WHERE kind IN ('movie', 'show')`)
	return kids, err
}

// PicksOptions is what a person may choose from: the genres and decades of the
// titles they may see.
type PicksOptions struct {
	Genres  []string `json:"genres"`
	Decades []int    `json:"decades"`
}

// PicksOptions reads the choices. A genre only hidden titles have is not one.
func (c *Catalog) PicksOptions(ctx context.Context, pol policy.Policy, userID int64) (PicksOptions, error) {
	q := c.newHomeQuery(ctx, pol, userID, 0)
	titles, err := c.pickTitles(q, []policy.Policy{pol})
	if err != nil {
		return PicksOptions{}, err
	}
	byGenre, byDecade := map[string][]int64{}, map[int][]int64{}
	for _, t := range titles {
		for _, g := range plainGenres(t.genres) {
			byGenre[g] = append(byGenre[g], t.id)
		}
		if t.film.year.Int64 > 0 {
			d := int(t.film.year.Int64) / 10 * 10
			byDecade[d] = append(byDecade[d], t.id)
		}
	}
	genres, err := visibleChoices(q, byGenre)
	if err != nil {
		return PicksOptions{}, err
	}
	decades, err := visibleChoices(q, byDecade)
	if err != nil {
		return PicksOptions{}, err
	}
	slices.Sort(genres)
	slices.Sort(decades)
	slices.Reverse(decades)
	return PicksOptions{Genres: genres, Decades: decades}, nil
}

// visibleChoices are the keys with at least one title the caller may see. Each
// round checks a few titles of every key still unsettled, so most libraries
// take one query.
func visibleChoices[K comparable](q *homeQuery, titles map[K][]int64) ([]K, error) {
	out := []K{}
	for at, step := 0, 2; len(titles) > 0; at, step = at+step, min(step*4, 400) {
		var ask []int64
		for _, ids := range titles {
			ask = append(ask, ids[at:min(at+step, len(ids))]...)
		}
		slices.Sort(ask)
		ok, err := q.visibleSet(slices.Compact(ask))
		if err != nil {
			return nil, err
		}
		for k, ids := range titles {
			switch {
			case slices.ContainsFunc(ids[at:min(at+step, len(ids))], func(id int64) bool { return ok[id] }):
				out = append(out, k)
				delete(titles, k)
			case at+step >= len(ids):
				delete(titles, k)
			}
		}
	}
	return out, nil
}

// DismissPick keeps a movie or show out of the caller's picks, or with dismiss
// false lets it back in, whichever copy of it was dismissed. An item the caller
// cannot see is ErrNotFound.
func (c *Catalog) DismissPick(ctx context.Context, pol policy.Policy, userID, itemID int64, dismiss bool) error {
	cond, args := pol.ItemCond("i")
	var f filmID
	err := c.DB.QueryRowContext(ctx, `SELECT i.kind, i.title, i.year, i.tmdb_id, COALESCE(i.imdb_id, '') FROM items i
		WHERE i.id = ? AND i.kind IN ('movie', 'show') AND `+cond, append([]any{itemID}, args...)...).Scan(&f.kind, &f.title, &f.year, &f.tmdb, &f.imdb)
	if errors.Is(err, sql.ErrNoRows) {
		return ErrNotFound
	}
	if err != nil {
		return err
	}
	if dismiss {
		_, err = c.DB.ExecContext(ctx, `INSERT INTO picks_dismissed (user_id, item_id, dismissed_at) VALUES (?, ?, ?)
			ON CONFLICT (user_id, item_id) DO UPDATE SET dismissed_at = excluded.dismissed_at`, userID, itemID, c.now().UnixMilli())
		return err
	}
	f.title = strings.ToLower(f.title)
	var back filmSet
	back.add(f)
	dismissed, err := c.dismissedFilms(ctx, userID)
	if err != nil {
		return err
	}
	ids := []int64{itemID}
	for _, d := range dismissed {
		if back.has(d.film) {
			ids = append(ids, d.id)
		}
	}
	_, err = c.DB.ExecContext(ctx, `DELETE FROM picks_dismissed WHERE user_id = ? AND item_id IN (`+placeholders(len(ids))+`)`,
		append([]any{userID}, int64Args(ids)...)...)
	return err
}

// maxDismissed is how many titles the dismissed list shows.
const maxDismissed = 200

// DismissedPicks lists the titles the caller has dismissed, newest first: each
// once, by a copy they may see, and left out when there is none.
func (c *Catalog) DismissedPicks(ctx context.Context, pol policy.Policy, userID int64) ([]ItemSummary, error) {
	dismissed, err := c.dismissedFilms(ctx, userID)
	if err != nil || len(dismissed) == 0 {
		return []ItemSummary{}, err
	}
	q := c.newHomeQuery(ctx, pol, userID, 0)
	titles, err := c.pickTitles(q, []policy.Policy{pol})
	if err != nil {
		return nil, err
	}
	var listed filmSet
	var copies [][]int64 // each title's, the dismissed one first
	for _, d := range dismissed {
		if listed.has(d.film) {
			continue
		}
		listed.add(d.film)
		var self filmSet
		self.add(d.film)
		ids := []int64{d.id}
		for i := range titles {
			if titles[i].id != d.id && self.has(titles[i].film) {
				ids = append(ids, titles[i].id)
			}
		}
		copies = append(copies, ids)
	}
	// The limit is on what the caller may see, so hidden titles never push
	// others off the list.
	var show []int64
	for batch := range slices.Chunk(copies, maxDismissed) {
		ok, err := q.visibleSet(slices.Concat(batch...))
		if err != nil {
			return nil, err
		}
		for _, ids := range batch {
			if i := slices.IndexFunc(ids, func(id int64) bool { return ok[id] }); i >= 0 && len(show) < maxDismissed {
				show = append(show, ids[i])
			}
		}
		if len(show) == maxDismissed {
			break
		}
	}
	return c.Summaries(ctx, pol, userID, show)
}
