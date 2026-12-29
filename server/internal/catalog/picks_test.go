package catalog

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

func (f *homeFx) picks(pol policy.Policy, w PicksQuery, others ...policy.Policy) Picks {
	f.t.Helper()
	if w.Seed == nil {
		seed := int64(7)
		w.Seed = &seed
	}
	f.c.seasonCache = seasonCache{} // the test may have added titles
	p, err := f.c.Picks(context.Background(), pol, pol.UserID, others, w)
	if err != nil {
		f.t.Fatal(err)
	}
	return p
}

func pickTitlesOf(p Picks) []string {
	out := []string{}
	for _, x := range p.Picks {
		out = append(out, x.Item.Title)
	}
	slices.Sort(out)
	return out
}

func (f *homeFx) wantPicks(what string, p Picks, want ...string) {
	f.t.Helper()
	slices.Sort(want)
	if got := pickTitlesOf(p); !slices.Equal(got, want) {
		f.t.Errorf("%s: picks %q (empty %q), want %q", what, got, p.Empty, want)
	}
}

func relaxedOf(p Picks) []string {
	out := []string{}
	for _, r := range p.Relaxed {
		out = append(out, r.Choice)
	}
	return out
}

func reasonsOf(p Picks, title string) string {
	var out []string
	for _, x := range p.Picks {
		if x.Item.Title == title {
			for _, r := range x.Reasons {
				out = append(out, r.Text)
			}
		}
	}
	return strings.Join(out, " | ")
}

// runs sets how long a title's files (a show's episodes) are.
func (f *homeFx) runs(item int64, minutes int) {
	f.exec(`UPDATE media_versions SET duration_ms = ? WHERE item_id = ? OR item_id IN
		(SELECT e.id FROM items s JOIN items e ON e.parent_id = s.id WHERE s.parent_id = ?)`, minutes*60_000, item, item)
}

func TestPicksEachChoice(t *testing.T) {
	f := newHomeFx(t)
	f.runs(f.movie("Laugh", mo{genres: []string{"Comedy"}, imdb: 6, year: 2015}), 80)
	f.runs(f.movie("Chill", mo{genres: []string{"Thriller"}, imdb: 8, year: 1994}), 110)
	f.runs(f.movie("Tears", mo{genres: []string{"Drama"}, imdb: 7.5, year: 2012}), 130)
	sh, _ := f.show("Sitcom", mo{genres: []string{"Comedy"}, imdb: 7}, []int{2}, []time.Duration{day})
	f.runs(sh, 25)
	for _, c := range []struct {
		name string
		w    PicksQuery
		want []string
	}{
		{"funny", PicksQuery{Mood: "funny"}, []string{"Laugh", "Sitcom"}},
		{"suspenseful", PicksQuery{Mood: "suspenseful"}, []string{"Chill"}},
		{"nostalgic", PicksQuery{Mood: "nostalgic"}, []string{"Chill"}},
		{"surprise", PicksQuery{Mood: "surprise", Limit: 12}, []string{"Laugh", "Chill", "Tears", "Sitcom"}},
		{"movies", PicksQuery{Kind: "movie"}, []string{"Laugh", "Chill", "Tears"}},
		{"episodes", PicksQuery{Kind: "episode"}, []string{"Sitcom"}},
		{"genre, any case", PicksQuery{Genre: "drama"}, []string{"Tears"}},
		{"decade", PicksQuery{Decade: 1990}, []string{"Chill"}},
		{"rating", PicksQuery{MinRating: 7.5}, []string{"Chill", "Tears"}},
		{"under 90", PicksQuery{MaxMinutes: 90}, []string{"Laugh", "Sitcom"}},
		// Under means under: a limit equal to the running time leaves it out.
		{"under 80", PicksQuery{MaxMinutes: 80}, []string{"Sitcom"}},
	} {
		p := f.picks(f.friend, c.w)
		f.wantPicks(c.name, p, c.want...)
		if len(p.Relaxed) > 0 {
			t.Errorf("%s: dropped %v with titles that fit", c.name, relaxedOf(p))
		}
	}
}

func TestPicksRejectsWhatItDoesNotKnow(t *testing.T) {
	f := newHomeFx(t)
	for _, w := range []PicksQuery{{Mood: "hungry"}, {Audience: "cats"}, {Kind: "show"}, {Seen: "maybe"}, {MaxMinutes: -1}, {MinRating: 11},
		{Decade: 1995}, {Limit: 13}, {Exclude: make([]int64, MaxPicksExclude+1)}} {
		if _, err := f.c.Picks(context.Background(), f.friend, f.friendID, nil, w); !errors.Is(err, ErrPicksQuery) {
			t.Errorf("%+v: err %v, want ErrPicksQuery", w, err)
		}
	}
}

// The same request and seed give the same answer, and another seed another
// order, on a library big enough to have a choice.
func TestPicksRepeatWithTheSeed(t *testing.T) {
	f := newHomeFx(t)
	for i := range 60 {
		f.movie(fmt.Sprintf("Film %02d", i), mo{genres: []string{"Comedy"}, imdb: 7, year: 2010})
	}
	ask := func(seed int64) string {
		b, err := json.Marshal(f.picks(f.friend, PicksQuery{Mood: "funny", Seed: &seed}))
		if err != nil {
			t.Fatal(err)
		}
		return string(b)
	}
	first := ask(1)
	if again := ask(1); again != first {
		t.Error("the same seed gave two answers")
	}
	if ask(2) == first {
		t.Error("two seeds gave one answer")
	}
	p, err := f.c.Picks(context.Background(), f.friend, f.friendID, nil, PicksQuery{})
	if err != nil {
		t.Fatal(err)
	}
	again, err := f.c.Picks(context.Background(), f.friend, f.friendID, nil, PicksQuery{Seed: &p.Seed})
	if err != nil || !slices.Equal(pickTitlesOf(p), pickTitlesOf(again)) {
		t.Errorf("the seed in the answer does not repeat it: %q then %q, %v", pickTitlesOf(p), pickTitlesOf(again), err)
	}
}

// "Show me others" never repeats a title, or a copy of one, says when the
// library has run out, and starts again when nothing is left out.
func TestPicksShowOthersUntilTheyRunOut(t *testing.T) {
	f := newHomeFx(t)
	for i := range 7 {
		f.movie(fmt.Sprintf("Film %d", i), mo{genres: []string{"Comedy"}, tmdb: int64(100 + i), year: 2010 + i})
	}
	f.movie("Film 0, Extended", mo{genres: []string{"Comedy"}, tmdb: 100})
	var shown []int64
	seen := map[string]bool{}
	for press, want := range []int{3, 3, 1} {
		p := f.picks(f.friend, PicksQuery{Exclude: shown})
		if len(p.Picks) != want || p.More != (press < 2) {
			t.Fatalf("press %d: %d picks, more %v, want %d", press, len(p.Picks), p.More, want)
		}
		for _, x := range p.Picks {
			name, _, _ := strings.Cut(x.Item.Title, ",")
			if seen[name] {
				t.Errorf("%s was shown twice", name)
			}
			seen[name] = true
			shown = append(shown, x.Item.ID)
		}
	}
	p := f.picks(f.friend, PicksQuery{Exclude: shown})
	if len(p.Picks) != 0 || p.Empty != "ran_out" || p.Message == "" {
		t.Errorf("after everything: %d picks, %q %q", len(p.Picks), p.Empty, p.Message)
	}
	if p := f.picks(f.friend, PicksQuery{}); len(p.Picks) != 3 {
		t.Errorf("starting again: %d picks", len(p.Picks))
	}
}

// Choices are dropped in relaxOrder, only the ones in the way, and stay
// dropped on the next press; the time limit and kids never are.
func TestPicksRelaxOnlyWhatIsInTheWay(t *testing.T) {
	f := newHomeFx(t)
	f.runs(f.movie("Old Laugh", mo{genres: []string{"Comedy"}, imdb: 6, year: 1995, rating: "PG-13"}), 100)
	f.runs(f.movie("New Drama", mo{genres: []string{"Drama"}, imdb: 8, year: 2015, rating: "R"}), 100)

	p := f.picks(f.friend, PicksQuery{Mood: "funny", Decade: 2010})
	f.wantPicks("funny from the 2010s", p, "Old Laugh")
	if got := relaxedOf(p); !slices.Equal(got, []string{"decade"}) || !strings.Contains(p.Relaxed[0].Text, "2010s") {
		t.Errorf("dropped %v, want the decade, which goes before the mood", p.Relaxed)
	}
	// The decade goes first and does not help, so it comes back.
	p = f.picks(f.friend, PicksQuery{Mood: "suspenseful", Decade: 1990})
	f.wantPicks("suspenseful from the 1990s", p, "Old Laugh")
	if got := relaxedOf(p); !slices.Equal(got, []string{"mood"}) || p.Relaxed[0].Text != "Nothing suspenseful fits, so these are for any mood." {
		t.Errorf("dropped %v, want only the mood", p.Relaxed)
	}
	next := f.picks(f.friend, PicksQuery{Mood: "suspenseful", Decade: 1990, Exclude: []int64{f.ids["Old Laugh"]}})
	if next.Empty != "ran_out" {
		t.Errorf("the next press found %q, empty %q: it must not drop more choices", pickTitlesOf(next), next.Empty)
	}
	p = f.picks(f.friend, PicksQuery{MaxMinutes: 90})
	if len(p.Picks) != 0 || p.Empty != "time" {
		t.Errorf("under 90 minutes with only longer films: %q, empty %q", pickTitlesOf(p), p.Empty)
	}
	p = f.picks(f.friend, PicksQuery{Audience: "kids"})
	if len(p.Picks) != 0 || p.Empty != "audience" {
		t.Errorf("kids with PG-13 and R films: %q, empty %q", pickTitlesOf(p), p.Empty)
	}
	f.wantPicks("family", f.picks(f.friend, PicksQuery{Audience: "family"}), "Old Laugh")
}

// The kids audience holds for an admin too, who has no ceiling of their own:
// only known mild ratings, by the episode as well as the show.
func TestPicksForKids(t *testing.T) {
	f := newHomeFx(t)
	f.movie("Kind", mo{rating: "PG"})
	f.movie("Harsh", mo{rating: "R"})
	f.movie("Unrated", mo{})
	mild, eps := f.show("Cartoon", mo{}, []int{2}, []time.Duration{day})
	f.exec(`UPDATE items SET content_rating = 'TV-Y7' WHERE id = ?`, mild)
	f.exec(`UPDATE items SET content_rating = 'TV-MA' WHERE id = ?`, eps[0][0])
	for _, pol := range []policy.Policy{f.admin, f.friend, f.kid} {
		p := f.picks(pol, PicksQuery{Audience: "kids", Limit: 12})
		f.wantPicks(fmt.Sprintf("user %d", pol.UserID), p, "Kind", "Cartoon")
		for _, x := range p.Picks {
			if x.Item.Title == "Cartoon" && x.Episode.ID != eps[0][1] {
				t.Errorf("user %d: episode %d, want the second: the first is TV-MA", pol.UserID, x.Episode.ID)
			}
			if r := reasonsOf(p, "Cartoon"); strings.Contains(r, "first episode") || !strings.Contains(r, "You have not watched it") {
				t.Errorf("the second episode's reasons: %q", r)
			}
		}
		if !strings.Contains(reasonsOf(p, "Kind"), "Rated PG") {
			t.Errorf("reasons %q", reasonsOf(p, "Kind"))
		}
	}
}

// Titles with nothing known about them are still picked, said to be little
// known, and never claimed to suit a mood.
func TestPicksWithoutMetadata(t *testing.T) {
	f := newHomeFx(t)
	id := f.movie("Mystery Tape", mo{})
	f.exec(`UPDATE items SET year = NULL WHERE id = ?`, id)
	f.exec(`UPDATE media_versions SET duration_ms = NULL, probe_status = 'error' WHERE item_id = ?`, id)
	p := f.picks(f.admin, PicksQuery{Mood: "funny", Decade: 1990, MinRating: 7})
	f.wantPicks("bare title", p, "Mystery Tape")
	if p.Picks[0].Confidence != "low" || !slices.Equal(relaxedOf(p), []string{"decade", "min_rating", "mood"}) {
		t.Errorf("confidence %q, dropped %v", p.Picks[0].Confidence, relaxedOf(p))
	}
	if r := reasonsOf(p, "Mystery Tape"); strings.Contains(r, "funny") || !strings.Contains(r, "Little is known") {
		t.Errorf("reasons %q", r)
	}
	// A running time that is not known is never said to be inside a limit.
	if p := f.picks(f.admin, PicksQuery{MaxMinutes: 120}); p.Empty != "time" {
		t.Errorf("under two hours: %q, empty %q", pickTitlesOf(p), p.Empty)
	}
	if p := newHomeFx(t).picks(f.admin, PicksQuery{Mood: "funny"}); p.Empty != "nothing" || p.Message == "" {
		t.Errorf("an empty library: %q %q", p.Empty, p.Message)
	}
}

func TestPicksFromHistory(t *testing.T) {
	f := newHomeFx(t)
	seen := f.movie("Seen", mo{genres: []string{"Crime", "Drama"}, directors: []string{"Ana Voss"}, tmdb: 1})
	f.watched(f.friendID, seen, 60*day)
	lately := f.movie("Lately", mo{tmdb: 2})
	f.watched(f.friendID, lately, 3*day)
	f.movie("Seen, Other Copy", mo{tmdb: 1})
	f.movie("Kindred", mo{genres: []string{"Crime"}, directors: []string{"Ana Voss"}})
	f.movie("Stranger", mo{genres: []string{"Western"}})

	f.wantPicks("unwatched", f.picks(f.friend, PicksQuery{Seen: "unwatched", Limit: 12}), "Kindred", "Stranger")
	p := f.picks(f.friend, PicksQuery{Seen: "again", Limit: 12})
	if len(p.Picks) != 2 || !p.Picks[0].Item.Watch.Played && !p.Picks[1].Item.Watch.Played {
		t.Errorf("again: %q", pickTitlesOf(p))
	}
	for _, x := range f.picks(f.friend, PicksQuery{HideRecent: true, Limit: 12}).Picks {
		if x.Item.Title == "Lately" {
			t.Error("a film watched three days ago is not hidden")
		}
	}
	p = f.picks(f.friend, PicksQuery{Seen: "unwatched", Limit: 12})
	if r := reasonsOf(p, "Kindred"); !strings.Contains(r, "Directed by Ana Voss, like Seen, which you watched") {
		t.Errorf("Kindred: %q", r)
	}
	if r := reasonsOf(p, "Stranger"); strings.Contains(r, "like") || r != "You have not watched it" {
		t.Errorf("Stranger: %q", r)
	}
	// Another person's history is another person's: the admin watched nothing.
	if n := len(f.picks(f.admin, PicksQuery{Seen: "unwatched", Limit: 12}).Picks); n != 4 {
		t.Errorf("the admin has %d unwatched titles, want 4", n)
	}
}

// Of a show, the pick is the caller's next episode, with the limits held to
// that episode and not to another one that happens to be shorter.
func TestPicksTheRightEpisode(t *testing.T) {
	f := newHomeFx(t)
	_, eps := f.show("Serial", mo{}, []int{2, 2}, []time.Duration{day, day})
	episode := func(what string, w PicksQuery, want int64) string {
		t.Helper()
		p := f.picks(f.friend, w)
		if len(p.Picks) != 1 || p.Picks[0].Episode == nil || p.Picks[0].Episode.ID != want {
			t.Fatalf("%s: %+v", what, p)
		}
		return reasonsOf(p, "Serial")
	}
	if r := episode("a new show", PicksQuery{}, eps[0][0]); !strings.Contains(r, "from the first episode") {
		t.Errorf("new show: %q", r)
	}
	f.watched(f.friendID, eps[0][0], 3*day)
	f.watched(f.friendID, eps[0][1], 2*day)
	if r := episode("after season 1", PicksQuery{Unfinished: true, Seen: "unwatched"}, eps[1][0]); !strings.Contains(r, "next episode of a show you started") {
		t.Errorf("started show: %q", r)
	}
	f.exec(`UPDATE media_versions SET duration_ms = 1200000 WHERE item_id = ?`, eps[1][1])
	if p := f.picks(f.friend, PicksQuery{MaxMinutes: 30}); p.Empty != "time" {
		t.Errorf("only a later episode is short enough: %q, empty %q", pickTitlesOf(p), p.Empty)
	}
	f.watched(f.friendID, eps[1][0], day)
	f.watched(f.friendID, eps[1][1], day)
	if p := f.picks(f.friend, PicksQuery{Seen: "unwatched"}); !slices.Equal(relaxedOf(p), []string{"seen"}) {
		t.Errorf("a finished show as unwatched: dropped %v", relaxedOf(p))
	}
	if r := episode("again", PicksQuery{Seen: "again"}, eps[0][0]); !strings.Contains(r, "every episode") {
		t.Errorf("finished show: %q", r)
	}
}

// The next film of a started series is the first one left that the caller may
// see, and an unstarted series is not offered from the middle.
func TestPicksTheNextFilm(t *testing.T) {
	f := newHomeFx(t)
	one := f.movie("Saga One", mo{year: 2001, coll: 9})
	f.movie("Saga Two", mo{year: 2003, coll: 9, res: "4K"}) // hidden from the friend
	f.movie("Saga Three", mo{year: 2005, coll: 9, imdb: 9})
	f.movie("Saga Four", mo{year: 2007, coll: 9, imdb: 9})
	f.movie("Alone", mo{year: 2007})
	f.watched(f.friendID, one, 400*day)
	f.watched(f.adminID, one, 400*day)
	p := f.picks(f.friend, PicksQuery{Unfinished: true})
	f.wantPicks("friend", p, "Saga Three")
	if r := reasonsOf(p, "Saga Three"); !strings.Contains(r, "next film in a series you started") {
		t.Errorf("reasons %q", r)
	}
	f.wantPicks("admin", f.picks(f.admin, PicksQuery{Unfinished: true}), "Saga Two")
	// Two films of a series do not share a set while anything else fits.
	for seed := range int64(20) {
		p := f.picks(as(f.friend, f.outsiderID), PicksQuery{Seed: &seed, Limit: 2})
		if got := pickTitlesOf(p); !slices.Contains(got, "Alone") {
			t.Fatalf("seed %d: %q, two films of one series", seed, got)
		}
	}
}

// as is pol for another user.
func as(pol policy.Policy, id int64) policy.Policy { pol.UserID = id; return pol }

func TestDismissedPicks(t *testing.T) {
	f := newHomeFx(t)
	no := f.movie("No Thanks", mo{tmdb: 5})
	f.movie("No Thanks, 4K", mo{tmdb: 5})
	f.movie("Yes", mo{tmdb: 6})
	secret := f.movie("Hidden", mo{labels: []string{"secret"}})
	ctx := context.Background()
	if err := f.c.DismissPick(ctx, f.friend, f.friendID, no, true); err != nil {
		t.Fatal(err)
	}
	if err := f.c.DismissPick(ctx, f.friend, f.friendID, secret, true); !errors.Is(err, ErrNotFound) {
		t.Errorf("dismissing a hidden title: %v", err)
	}
	f.wantPicks("dismissed, with its copy", f.picks(f.friend, PicksQuery{}), "Yes")
	if n := len(f.picks(f.outsider, PicksQuery{Limit: 12}).Picks); n != 3 {
		t.Errorf("another person has %d picks, want 3: a dismissal is one person's", n)
	}
	if err := f.c.DismissPick(ctx, f.friend, f.friendID, f.ids["Yes"], true); err != nil {
		t.Fatal(err)
	}
	if p := f.picks(f.friend, PicksQuery{Mood: "funny"}); p.Empty != "dismissed" {
		t.Errorf("everything dismissed: %q, empty %q", pickTitlesOf(p), p.Empty)
	}
	items, err := f.c.DismissedPicks(ctx, f.friend, f.friendID)
	if err != nil || len(items) != 2 {
		t.Fatalf("dismissed list: %v, %v", items, err)
	}
	if err := f.c.DismissPick(ctx, f.friend, f.friendID, no, false); err != nil {
		t.Fatal(err)
	}
	if n := len(f.picks(f.friend, PicksQuery{}).Picks); n != 1 {
		t.Errorf("after taking it back: %d picks", n)
	}
}

// Every pick, of every request, is one the caller and every participant may
// open, episode included.
func TestPicksHoldEveryPolicy(t *testing.T) {
	f := newHomeFx(t)
	f.movie("Everyone", mo{rating: "PG"})
	f.movie("Adults", mo{rating: "R"})
	f.movie("Four K", mo{rating: "PG", res: "4K"})
	f.movie("Labelled", mo{rating: "PG", labels: []string{"secret"}})
	sh, eps := f.show("Serial", mo{}, []int{3}, []time.Duration{day})
	f.exec(`UPDATE items SET content_rating = 'TV-PG' WHERE id = ?`, sh)
	f.exec(`UPDATE items SET content_rating = 'TV-MA' WHERE id = ?`, eps[0][0])
	noTV := as(policy.Policy{LibraryIDs: []int64{f.movies}}, f.outsiderID)

	all := PicksQuery{Limit: 12}
	f.wantPicks("control: the admin alone", f.picks(f.admin, all), "Everyone", "Adults", "Four K", "Labelled", "Serial")
	f.wantPicks("with the friend", f.picks(f.admin, all, f.friend), "Everyone", "Adults", "Serial")
	p := f.picks(f.admin, all, f.friend, f.kid)
	f.wantPicks("with the friend and the kid", p, "Everyone", "Serial")
	for _, x := range p.Picks {
		if x.Episode != nil && x.Episode.ID != eps[0][1] {
			t.Errorf("episode %d, want the first the kid may see", x.Episode.ID)
		}
	}
	f.wantPicks("with someone without the TV library", f.picks(f.admin, all, f.friend, f.kid, noTV), "Everyone")
	// The kid asking with an adult gains nothing.
	f.wantPicks("the kid with the admin", f.picks(f.kid, all, f.admin), "Everyone", "Four K", "Labelled", "Serial")
	// A choice nothing fits is dropped; a policy is not.
	f.wantPicks("unfitting choices", f.picks(f.admin, PicksQuery{Genre: "Western", Limit: 12}, f.friend, f.kid), "Everyone", "Serial")
	f.exec(`UPDATE items SET content_rating = 'R' WHERE kind IN ('movie', 'show')`)
	if p := f.picks(f.admin, all, f.kid); p.Empty != "together" {
		t.Errorf("nothing for both: %q, empty %q", pickTitlesOf(p), p.Empty)
	}
}

// Nothing in the answer depends on what a participant has watched, started,
// played or dismissed: the whole answer is the same, byte for byte, whatever
// their history. That is what makes adding or removing them say nothing.
func TestPicksTellNothingOfAnothersHistory(t *testing.T) {
	f := newHomeFx(t)
	for i := range 12 {
		f.movie(fmt.Sprintf("Film %02d", i), mo{genres: []string{"Comedy", "Crime"}, directors: []string{fmt.Sprintf("D %d", i%3)},
			imdb: 6 + float64(i%3), coll: int64(1 + i%4), year: 2000 + i, tmdb: int64(100 + i)})
	}
	_, eps := f.show("Serial", mo{genres: []string{"Comedy"}}, []int{4}, []time.Duration{day})
	f.watched(f.adminID, f.ids["Film 03"], 100*day)
	queries := []PicksQuery{{Limit: 12}, {Seen: "unwatched", Limit: 12}, {Seen: "again"}, {HideRecent: true, Limit: 12}, {Unfinished: true},
		{Mood: "funny", Limit: 12}, {Kind: "episode"}, {Seen: "unwatched", MinRating: 8, Exclude: []int64{f.ids["Film 02"]}}}
	answers := func(others ...policy.Policy) []string {
		var out []string
		f.c.alikeCache = alikeCache{}
		for _, w := range queries {
			p := f.picks(f.admin, w, others...)
			p.Restricted = false // says only that the request named others
			b, err := json.Marshal(p)
			if err != nil {
				t.Fatal(err)
			}
			out = append(out, string(b))
		}
		return out
	}
	open := policy.Policy{UserID: f.friendID, LibraryIDs: []int64{f.movies, f.tv}}
	alone, before := answers(), answers(open)
	for i := range 12 {
		if i%2 == 0 {
			f.watched(f.friendID, f.ids[fmt.Sprintf("Film %02d", i)], time.Duration(1+i)*day)
		} else {
			f.play(f.friendID, f.ids[fmt.Sprintf("Film %02d", i)], day, 2)
		}
	}
	f.watched(f.friendID, eps[0][0], day)
	f.watched(f.friendID, eps[0][1], day)
	if err := f.c.DismissPick(context.Background(), open, f.friendID, f.ids["Film 01"], true); err != nil {
		t.Fatal(err)
	}
	after := answers(open)
	for i := range queries {
		if after[i] != before[i] {
			t.Errorf("%+v: the answer changed with the friend's history\nbefore %s\nafter  %s", queries[i], before[i], after[i])
		}
		if after[i] != alone[i] {
			t.Errorf("%+v: adding a friend with the same access changed the answer", queries[i])
		}
	}
	// Control: the caller's own history does change it.
	f.watched(f.adminID, eps[0][0], day)
	if again := answers(open); again[6] == before[6] {
		t.Error("control: the caller's own watched episode changed nothing")
	}
}

// A title the caller finished is not named to a group somebody in which may
// not see it.
func TestPicksDoNotNameAHiddenAnchor(t *testing.T) {
	f := newHomeFx(t)
	g := []string{"Crime", "Drama"}
	f.watched(f.adminID, f.movie("Grim Business", mo{genres: g, rating: "R"}), 60*day)
	f.movie("Soft Crime", mo{genres: g, rating: "PG"})
	w := PicksQuery{Seen: "unwatched"}
	if r := reasonsOf(f.picks(f.admin, w), "Soft Crime"); !strings.Contains(r, "Grim Business") {
		t.Fatalf("control: %q", r)
	}
	if b, _ := json.Marshal(f.picks(f.admin, w, f.kid)); strings.Contains(string(b), "Grim") {
		t.Errorf("with the kid: %s", b)
	}
}

// A lent movie cannot be played, so it is not a pick, except on the borrower's
// own device.
func TestPicksLeaveOutALentMovie(t *testing.T) {
	f := newHomeFx(t)
	lent := f.movie("Lent", mo{})
	f.movie("Here", mo{})
	due := f.now.Add(day).UnixMilli()
	f.exec(`INSERT INTO loans (item_id, borrower_user_id, title, borrower, created_at, due_at) VALUES (?, ?, 'Lent', 'x', 1, ?)`, lent, f.outsiderID, due)
	pol := f.friend
	pol.AsOf = f.now.UnixMilli()
	f.wantPicks("lent out", f.picks(pol, PicksQuery{}), "Here")
	borrower := policy.Policy{UserID: f.outsiderID, LibraryIDs: []int64{f.movies}, Borrower: true, LoanItemID: lent, AsOf: pol.AsOf}
	f.wantPicks("the borrower", f.picks(borrower, PicksQuery{}), "Lent")
}

// The genres and decades to choose from never name one that only hidden titles
// have.
func TestPicksOptions(t *testing.T) {
	f := newHomeFx(t)
	f.movie("Shown", mo{genres: []string{"Comedy"}, year: 1994})
	for i := range 30 {
		f.movie(fmt.Sprintf("Hidden %d", i), mo{genres: []string{"Slasher", "Drama"}, year: 1971, labels: []string{"secret"}})
	}
	f.movie("Late", mo{genres: []string{"Drama"}, year: 2003})
	f.show("Serial", mo{genres: []string{"Sci-Fi & Fantasy", "TV Movie"}}, []int{1}, []time.Duration{day})
	o, err := f.c.PicksOptions(context.Background(), f.friend, f.friendID)
	if err != nil {
		t.Fatal(err)
	}
	if !slices.Equal(o.Genres, []string{"Comedy", "Drama", "Fantasy", "Science Fiction"}) || !slices.Equal(o.Decades, []int{2010, 2000, 1990}) {
		t.Errorf("options %+v", o)
	}
	o, err = f.c.PicksOptions(context.Background(), f.admin, f.adminID)
	if err != nil || !slices.Contains(o.Genres, "Slasher") || !slices.Contains(o.Decades, 1970) {
		t.Errorf("control: the admin's options %+v, %v", o, err)
	}
}

// Once the titles are cached, a press costs a handful of queries, however big
// the library, and never the ranking again.
func TestPicksQueryCount(t *testing.T) {
	f := newHomeFx(t)
	for i := range 300 {
		f.movie(fmt.Sprintf("Film %d", i), mo{genres: []string{"Comedy", "Crime"}, imdb: 5 + float64(i%5), year: 1980 + i%40})
	}
	f.watched(f.friendID, f.ids["Film 7"], 60*day)
	ctx := context.Background()
	rec := f.record()
	if _, err := f.c.Picks(ctx, f.friend, f.friendID, nil, PicksQuery{}); err != nil {
		t.Fatal(err)
	}
	run := rec.During(func() {
		if _, err := f.c.Picks(ctx, f.friend, f.friendID, nil, PicksQuery{Mood: "funny", Seen: "unwatched"}); err != nil {
			t.Fatal(err)
		}
	})
	if n, r := len(run), rankings(run); n == 0 || n > 12 || r > 0 {
		t.Errorf("a second press took %d queries and ranked %d times, want at most 12 and none", n, r)
	}
}

// The limits that are never dropped are held to what the database says now,
// not to titles cached up to two minutes ago.
func TestPicksHoldLimitsToCurrentFacts(t *testing.T) {
	f := newHomeFx(t)
	rated := f.movie("Rated Since", mo{})
	longer := f.movie("Longer Since", mo{})
	sh, _ := f.show("Show Rated Since", mo{}, []int{1}, []time.Duration{day})
	ask := func(w PicksQuery) []string {
		t.Helper()
		p, err := f.c.Picks(context.Background(), f.admin, f.adminID, nil, w)
		if err != nil {
			t.Fatal(err)
		}
		return pickTitlesOf(p)
	}
	family, short := PicksQuery{Audience: "family"}, PicksQuery{MaxMinutes: 120, Kind: "movie"}
	if a, b := ask(family), ask(short); len(a) != 3 || len(b) != 2 {
		t.Fatalf("control: %q and %q", a, b)
	}
	f.exec(`UPDATE items SET content_rating = 'R' WHERE id = ?`, rated)
	f.exec(`UPDATE items SET content_rating = 'TV-MA' WHERE id = ?`, sh)
	f.runs(longer, 150)
	if got := ask(family); !slices.Equal(got, []string{"Longer Since"}) {
		t.Errorf("family, with the titles still cached: %q", got)
	}
	if got := ask(short); !slices.Equal(got, []string{"Rated Since"}) {
		t.Errorf("under two hours, with the titles still cached: %q", got)
	}
}

// For kids, an episode with a rating of its own needs a known mild one; one
// with none goes by its show's.
func TestPicksForKidsByTheEpisodesOwnRating(t *testing.T) {
	f := newHomeFx(t)
	sh, eps := f.show("Cartoon", mo{}, []int{3}, []time.Duration{day})
	f.exec(`UPDATE items SET content_rating = 'TV-PG' WHERE id = ?`, sh)
	f.exec(`UPDATE items SET content_rating = 'NR' WHERE id = ?`, eps[0][0])
	f.exec(`UPDATE items SET content_rating = 'Unrated' WHERE id = ?`, eps[0][1])
	if p := f.picks(f.admin, PicksQuery{Audience: "kids"}); len(p.Picks) != 1 || p.Picks[0].Episode.ID != eps[0][2] {
		t.Errorf("picks %+v, want the third episode, the only one without a rating of its own", p.Picks)
	}
	f.exec(`UPDATE items SET content_rating = 'NR' WHERE id = ?`, eps[0][2])
	if p := f.picks(f.admin, PicksQuery{Audience: "kids"}); p.Empty != "audience" {
		t.Errorf("only NR episodes: %q, empty %q", pickTitlesOf(p), p.Empty)
	}
	if p := f.picks(f.admin, PicksQuery{}); len(p.Picks) != 1 || p.Picks[0].Episode.ID != eps[0][0] {
		t.Errorf("control: without the kids audience, picks %+v", p.Picks)
	}
}

// Of a show's copies, the pick is the one watched last that can be opened, and
// the episode is always the one that copy's Play button starts.
func TestPicksGoOnWithTheCopyWatchedLast(t *testing.T) {
	f := newHomeFx(t)
	a, first := f.show("Serial", mo{genres: []string{"Drama"}}, []int{3}, []time.Duration{day})
	b, second := f.show("Serial, Again", mo{}, []int{3}, []time.Duration{day})
	f.exec(`UPDATE items SET tmdb_id = 9 WHERE id IN (?, ?)`, a, b)
	// The first copy's opening file holds two episodes.
	f.exec(`UPDATE items SET episode_number_end = 2 WHERE id = ?`, first[0][0])
	f.exec(`UPDATE items SET episode_number = episode_number + 1 WHERE id IN (?, ?)`, first[0][1], first[0][2])
	want := func(what string, w PicksQuery, show, episode int64, reason string) {
		t.Helper()
		// Whatever the shuffle.
		for seed := range int64(12) {
			w.Seed = &seed
			p := f.picks(f.friend, w)
			if len(p.Picks) != 1 || p.Picks[0].Item.ID != show || p.Picks[0].Episode.ID != episode {
				t.Fatalf("%s, seed %d: %+v, want show %d, episode %d", what, seed, p.Picks, show, episode)
			}
			next, err := f.c.NextEpisode(context.Background(), f.friend, f.friendID, show, "show")
			if err != nil || next.ID != episode {
				t.Fatalf("%s: Play starts %+v, %v, not the pick's episode %d", what, next, err, episode)
			}
			if r := reasonsOf(p, p.Picks[0].Item.Title); !strings.Contains(r, reason) {
				t.Errorf("%s: reasons %q, want %q", what, r, reason)
			}
		}
	}
	const started = "The next episode of a show you started"
	f.watched(f.friendID, first[0][0], 5*day)
	want("one copy started", PicksQuery{Seen: "unwatched"}, a, first[0][1], started)
	want("and asked for", PicksQuery{Unfinished: true}, a, first[0][1], started)
	f.watched(f.friendID, second[0][0], 2*day)
	want("then the other", PicksQuery{Seen: "unwatched"}, b, second[0][1], started)
	// The copy watched last has no genres: the older one, which has, does not
	// step in for it.
	want("which does not match a choice", PicksQuery{Genre: "Drama"}, b, second[0][1], started)
	f.exec(`UPDATE items SET missing_since = 1 WHERE id = ?`, b)
	want("which is gone", PicksQuery{Seen: "unwatched"}, a, first[0][1], started)
	// A finished copy is not offered as new through the other.
	f.exec(`UPDATE items SET missing_since = NULL WHERE id = ?`, b)
	f.watched(f.friendID, second[0][1], day)
	f.watched(f.friendID, second[0][2], day)
	if p := f.picks(f.friend, PicksQuery{Seen: "unwatched"}); !slices.Equal(relaxedOf(p), []string{"seen"}) {
		t.Errorf("the copy watched last is finished: picks %+v, dropped %v", p.Picks, relaxedOf(p))
	}
	// Nothing watched in any copy that can be opened: a fresh start, and not
	// said to be the next one.
	f.exec(`DELETE FROM watch_state WHERE item_id IN (?, ?, ?)`, second[0][0], second[0][1], second[0][2])
	f.exec(`UPDATE items SET missing_since = 1 WHERE id = ?`, a)
	want("the started copy is gone", PicksQuery{}, b, second[0][0], "You have started it before")
}

// After the last ordinary episode Play goes on to the specials, and so does a
// pick.
func TestPicksFollowPlayIntoTheSpecials(t *testing.T) {
	f := newHomeFx(t)
	sh, eps := f.show("Serial", mo{}, []int{1}, []time.Duration{day})
	season := f.exec(`INSERT INTO items (library_id, kind, parent_id, group_key, title, sort_title, season_number, added_at, updated_at)
		VALUES (?, 'season', ?, '0', 'Specials', 'Specials', 0, 1, 1)`, f.tv, sh)
	special := f.exec(`INSERT INTO items (library_id, kind, parent_id, group_key, title, sort_title, season_number, episode_number, added_at, updated_at)
		VALUES (?, 'episode', ?, '1', 'Special', 'Special', 0, 1, 1, 1)`, f.tv, season)
	f.version(special, f.tv, "1080p", 1)
	f.watched(f.friendID, eps[0][0], day)
	next, err := f.c.NextEpisode(context.Background(), f.friend, f.friendID, sh, "show")
	if err != nil || next.ID != special {
		t.Fatalf("control: Play starts %+v, %v", next, err)
	}
	if p := f.picks(f.friend, PicksQuery{Seen: "unwatched"}); len(p.Picks) != 1 || p.Picks[0].Episode.ID != special {
		t.Errorf("picks %+v, want the special Play starts", p.Picks)
	}
}

// Titles the caller may no longer see never push others off the dismissed list.
func TestDismissedPicksLimitCountsWhatIsVisible(t *testing.T) {
	f := newHomeFx(t)
	old := f.movie("Dismissed Long Ago", mo{})
	f.exec(`INSERT INTO picks_dismissed (user_id, item_id, dismissed_at) VALUES (?, ?, 1)`, f.friendID, old)
	for i := range maxDismissed + 5 {
		id := f.movie(fmt.Sprintf("Hidden %03d", i), mo{labels: []string{"secret"}})
		f.exec(`INSERT INTO picks_dismissed (user_id, item_id, dismissed_at) VALUES (?, ?, 2)`, f.friendID, id)
	}
	items, err := f.c.DismissedPicks(context.Background(), f.friend, f.friendID)
	if err != nil || len(items) != 1 || items[0].ID != old {
		t.Errorf("%d in the list, %v, want the one that can be seen", len(items), err)
	}
	if items, err := f.c.DismissedPicks(context.Background(), f.admin, f.friendID); err != nil || len(items) != maxDismissed {
		t.Errorf("control: with all of them visible, %d in the list, %v", len(items), err)
	}
}

// A show's cached length never rules it out: its next episode's length now does.
func TestPicksCheckAShowsLengthNow(t *testing.T) {
	f := newHomeFx(t)
	_, eps := f.show("Serial", mo{}, []int{1}, []time.Duration{day})
	f.version(eps[0][0], f.tv, "720p", 1)
	f.exec(`UPDATE media_versions SET duration_ms = CASE resolution WHEN '720p' THEN 3600000 ELSE 1200000 END WHERE item_id = ?`, eps[0][0])
	ask := func() Picks {
		t.Helper()
		p, err := f.c.Picks(context.Background(), f.friend, f.friendID, nil, PicksQuery{MaxMinutes: 30})
		if err != nil {
			t.Fatal(err)
		}
		return p
	}
	if p := ask(); p.Empty != "time" {
		t.Fatalf("control: with an hour long version, %q", pickTitlesOf(p))
	}
	f.exec(`UPDATE media_versions SET missing_since = 1 WHERE resolution = '720p' AND item_id = ?`, eps[0][0])
	f.wantPicks("with only the 20 minute one left, and the titles still cached", ask(), "Serial")
}

// A dismissal belongs to the title: when the copy it was made on is hidden, the
// list shows another copy, and taking that one back works.
func TestDismissedPicksThroughAnotherCopy(t *testing.T) {
	f := newHomeFx(t)
	gone := f.movie("Twice", mo{tmdb: 5})
	other := f.movie("Twice, Other Copy", mo{tmdb: 5})
	ctx := context.Background()
	if err := f.c.DismissPick(ctx, f.friend, f.friendID, gone, true); err != nil {
		t.Fatal(err)
	}
	f.exec(`UPDATE items SET missing_since = 1 WHERE id = ?`, gone)
	items, err := f.c.DismissedPicks(ctx, f.friend, f.friendID)
	if err != nil || len(items) != 1 || items[0].ID != other {
		t.Fatalf("dismissed list %+v, %v, want the copy still there", items, err)
	}
	if err := f.c.DismissPick(ctx, f.friend, f.friendID, other, false); err != nil {
		t.Fatal(err)
	}
	f.wantPicks("taken back", f.picks(f.friend, PicksQuery{}), "Twice, Other Copy")
	// Both copies dismissed are one title in the list.
	f.exec(`UPDATE items SET missing_since = NULL WHERE id = ?`, gone)
	for _, id := range []int64{gone, other} {
		if err := f.c.DismissPick(ctx, f.friend, f.friendID, id, true); err != nil {
			t.Fatal(err)
		}
	}
	if items, err := f.c.DismissedPicks(ctx, f.friend, f.friendID); err != nil || len(items) != 1 {
		t.Errorf("both copies dismissed: %d in the list, %v", len(items), err)
	}
}

// Marking a film watched keeps when it was last played, which may be long ago:
// it is still something watched lately.
func TestPicksHideAFilmMarkedWatchedToday(t *testing.T) {
	f := newHomeFx(t)
	paused := f.movie("Paused Long Ago", mo{})
	f.movie("Other", mo{})
	at := f.now.Add(-200 * day).UnixMilli()
	f.exec(`INSERT INTO watch_state (user_id, item_id, position_ms, played, play_count, last_played_at, updated_at) VALUES (?, ?, 900000, 0, 0, ?, ?)`,
		f.friendID, paused, at, at)
	f.wantPicks("control: paused 200 days ago", f.picks(f.friend, PicksQuery{HideRecent: true}), "Other", "Paused Long Ago")
	if err := f.c.SetWatched(context.Background(), f.friend, f.friendID, paused, true, f.now.UnixMilli()); err != nil {
		t.Fatal(err)
	}
	f.wantPicks("marked watched today", f.picks(f.friend, PicksQuery{HideRecent: true}), "Other")
}

// Episodes whose length only the metadata knows keep a show inside a limit.
func TestPicksKnowAnEpisodesListedLength(t *testing.T) {
	f := newHomeFx(t)
	_, eps := f.show("Unprobed", mo{genres: []string{"Drama"}, imdb: 7}, []int{1}, []time.Duration{day})
	f.exec(`UPDATE media_versions SET duration_ms = NULL WHERE item_id = ?`, eps[0][0])
	if p := f.picks(f.friend, PicksQuery{MaxMinutes: 30}); p.Empty != "time" {
		t.Fatalf("control: no length known: %q", pickTitlesOf(p))
	}
	f.exec(`UPDATE items SET runtime_ms = 1500000 WHERE id = ?`, eps[0][0])
	p := f.picks(f.friend, PicksQuery{MaxMinutes: 30})
	f.wantPicks("with a listed 25 minutes", p, "Unprobed")
	if len(p.Picks) == 1 && p.Picks[0].Confidence != "high" {
		t.Errorf("confidence %q, with genres, rating and length all known", p.Picks[0].Confidence)
	}
}

// A pick always says why, also a film that was only started.
func TestPicksAlwaysHaveAReason(t *testing.T) {
	f := newHomeFx(t)
	started := f.movie("Half Seen", mo{genres: []string{"Western"}, imdb: 5})
	f.exec(`INSERT INTO watch_state (user_id, item_id, position_ms, played, play_count, last_played_at, updated_at) VALUES (?, ?, 900000, 0, 0, 1, 1)`,
		f.friendID, started)
	if r := reasonsOf(f.picks(f.friend, PicksQuery{}), "Half Seen"); r != "You have started it before" {
		t.Errorf("reasons %q", r)
	}
}

// Titles picked before are asked about again before a client shows them: what
// is no longer open to everyone goes, and the rest say how far the caller is.
func TestPicksAskedAboutAgain(t *testing.T) {
	f := newHomeFx(t)
	one := f.movie("One", mo{rating: "PG", genres: []string{"Comedy"}})
	two := f.movie("Two", mo{rating: "PG"})
	three := f.movie("Three", mo{rating: "PG"})
	f.movie("Other", mo{rating: "PG"})
	sh, eps := f.show("Serial", mo{}, []int{2}, []time.Duration{day})
	f.exec(`UPDATE items SET content_rating = 'TV-PG' WHERE id = ?`, sh)
	again := func(w PicksQuery, others ...policy.Policy) []string {
		t.Helper()
		w.Only, w.HideRecent = []int64{two, sh, one, three}, true
		p := f.picks(f.friend, w, others...)
		if len(p.Relaxed) > 0 || p.More {
			t.Errorf("dropped %v, more %v: want neither", relaxedOf(p), p.More)
		}
		var got []string
		for _, x := range p.Picks {
			got = append(got, x.Item.Title)
		}
		return got
	}
	want := func(what string, got []string, want ...string) {
		t.Helper()
		if !slices.Equal(got, want) {
			t.Errorf("%s: %q, want %q", what, got, want)
		}
	}
	// In the order asked, nothing else, and choices nothing fits are not held against them.
	want("all of them", again(PicksQuery{Mood: "funny", Genre: "Western", Seen: "again", Unfinished: true}, f.kid), "Two", "Serial", "One", "Three")

	// Begun since: still there, with the place to go on from, and the show's next episode.
	f.exec(`INSERT INTO watch_state (user_id, item_id, position_ms, last_played_at, updated_at) VALUES (?, ?, 600000, ?, ?)`, f.friendID, two, f.now.UnixMilli(), f.now.UnixMilli())
	f.watched(f.friendID, eps[0][0], 0)
	p := f.picks(f.friend, PicksQuery{Only: []int64{two, sh}, HideRecent: true, Seen: "unwatched"})
	if len(p.Picks) != 2 || p.Picks[0].Item.Watch.PositionMs != 600000 || p.Picks[1].Episode.ID != eps[0][1] {
		t.Fatalf("after watching: %+v", p.Picks)
	}

	// Each limit that is never dropped, changed since.
	f.exec(`UPDATE items SET content_rating = 'R' WHERE id = ?`, one)
	want("one is now rated R, with the kid", again(PicksQuery{}, f.kid), "Two", "Serial", "Three")
	want("one is now rated R, for kids", again(PicksQuery{Audience: "kids"}), "Two", "Serial", "Three")
	want("control: the friend alone", again(PicksQuery{}), "Two", "Serial", "One", "Three")
	lower := f.kid
	lower.MaxContentRating = "G"
	want("the kid's limit is lower", again(PicksQuery{}, lower))
	if err := f.c.DismissPick(context.Background(), f.friend, f.friendID, three, true); err != nil {
		t.Fatal(err)
	}
	want("dismissed since", again(PicksQuery{}), "Two", "Serial", "One")
	f.runs(two, 200)
	want("longer than the limit", again(PicksQuery{MaxMinutes: 150}), "Serial", "One")
	for what, only := range map[string][]int64{"none left": {three}, "none asked about": {}} {
		if p := f.picks(f.friend, PicksQuery{Only: only}); len(p.Picks) > 0 || p.Empty != "gone" || p.Message == "" {
			t.Errorf("%s: %d picks, empty %q, message %q", what, len(p.Picks), p.Empty, p.Message)
		}
	}
}

// The answer says when what plays by itself must not follow a pick, and rates
// what would play, so that every client goes by the same rule.
func TestPicksSayWhatTheyAreRatedAndForWhom(t *testing.T) {
	f := newHomeFx(t)
	f.movie("Film", mo{rating: "PG"})
	f.movie("Unknown", mo{})
	sh, eps := f.show("Serial", mo{}, []int{2}, []time.Duration{day})
	f.exec(`UPDATE items SET content_rating = 'TV-PG' WHERE id = ?`, sh)
	rated := func() string {
		var out []string
		for _, x := range f.picks(f.admin, PicksQuery{Limit: 12}).Picks {
			r := "none"
			if x.ContentRating != nil {
				r = *x.ContentRating
			}
			out = append(out, x.Item.Title+" "+r)
		}
		slices.Sort(out)
		return strings.Join(out, ", ")
	}
	if got := rated(); got != "Film PG, Serial TV-PG, Unknown none" {
		t.Errorf("rated %q", got)
	}
	f.exec(`UPDATE items SET content_rating = 'TV-14' WHERE id = ?`, eps[0][0])
	if got := rated(); got != "Film PG, Serial TV-14, Unknown none" {
		t.Errorf("an episode with its own rating: %q", got)
	}
	for _, c := range []struct {
		audience   string
		others     []policy.Policy
		restricted bool
	}{
		{"", nil, false}, {"solo", nil, false}, {"two", nil, false}, {"friends", nil, false},
		{"family", nil, true}, {"kids", nil, true}, {"", []policy.Policy{f.friend}, true},
	} {
		for _, w := range []PicksQuery{{Audience: c.audience}, {Audience: c.audience, Only: []int64{f.ids["Film"]}}} {
			if p := f.picks(f.admin, w, c.others...); p.Restricted != c.restricted {
				t.Errorf("audience %q with %d others, asked again %v: restricted %v", c.audience, len(c.others), w.Only != nil, p.Restricted)
			}
		}
	}
}
