package catalog

import (
	"context"
	"errors"
	"fmt"
	"slices"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

func (f *homeFx) related(pol policy.Policy, title string) []string {
	f.t.Helper()
	items, err := f.c.Related(context.Background(), pol, pol.UserID, f.ids[title])
	if err != nil {
		f.t.Fatal(err)
	}
	out := []string{}
	for _, it := range items {
		out = append(out, it.Title)
	}
	return out
}

func (f *homeFx) wantRelated(pol policy.Policy, title string, want ...string) {
	f.t.Helper()
	if got := f.related(pol, title); !slices.Equal(got, want) {
		f.t.Errorf("related to %s for user %d = %q, want %q", title, pol.UserID, got, want)
	}
}

func TestRelatedOrder(t *testing.T) {
	f := newHomeFx(t)
	heist := []string{"Crime", "Drama"}
	f.movie("Anchor", mo{year: 2000, genres: heist, directors: []string{"Ana Voss"}, coll: 5, tmdb: 1})
	// The series comes first and in release order, however little else it shares.
	f.movie("Series Three", mo{year: 2009, coll: 5})
	f.movie("Series Two", mo{year: 2004, coll: 5, imdb: 2})
	// Then by what is shared: director and genres, then two genres, nearest in
	// year, then rating, then name.
	f.movie("Same Director", mo{year: 1970, genres: heist, directors: []string{"Ana Voss"}})
	f.movie("Far Year", mo{year: 1980, genres: heist, imdb: 9.9})
	f.movie("Near Low", mo{year: 2001, genres: heist, imdb: 5})
	f.movie("Near High", mo{year: 1999, genres: heist, imdb: 8})
	f.movie("Near Unrated B", mo{year: 2001, genres: heist})
	f.movie("Near Unrated A", mo{year: 1999, genres: heist})
	// One genre in common is not enough.
	f.movie("One Genre", mo{year: 2000, genres: []string{"Drama"}, imdb: 9})
	// Shows are never in a movie's row, nor movies in a show's.
	f.show("A Show", mo{genres: heist, directors: []string{"Ana Voss"}}, []int{1}, []time.Duration{day})
	f.show("Other Show", mo{genres: heist}, []int{1}, []time.Duration{day})

	want := []string{"Series Two", "Series Three", "Same Director", "Near High", "Near Low", "Near Unrated A", "Near Unrated B", "Far Year"}
	f.wantRelated(f.admin, "Anchor", want...)
	f.wantRelated(f.admin, "Anchor", want...)
	f.wantRelated(f.admin, "A Show", "Other Show")
	f.wantRelated(f.admin, "One Genre")
}

func TestRelatedLeavesOutCopies(t *testing.T) {
	f := newHomeFx(t)
	g := []string{"Crime", "Drama"}
	f.movie("Anchor", mo{year: 2000, genres: g, tmdb: 1})
	f.movie("Other", mo{year: 2000, genres: g, tmdb: 2, imdb: 8})
	f.movie("Unmatched", mo{year: 2000, genres: g, imdb: 7})
	ms := f.now.UnixMilli()
	second := f.exec(`INSERT INTO libraries (name, kind, root_path, created_at, updated_at) VALUES ('Second', 'movie', '/s', ?, ?)`, ms, ms)
	copyOf := func(title, key string, tmdb any) {
		id := f.exec(`INSERT INTO items (library_id, kind, group_key, title, sort_title, year, tmdb_id, added_at, updated_at)
			VALUES (?, 'movie', ?, ?, ?, 2000, ?, ?, ?)`, second, key, title, title, tmdb, ms, ms)
		f.version(id, second, "1080p", ms)
		f.tags(id, mo{genres: g, imdb: 6})
	}
	copyOf("Anchor Again", "a1", 1) // same TMDb id, another name
	copyOf("ANCHOR", "a2", nil)     // no TMDb id: same title and year
	copyOf("Other", "o", 2)         // a second copy of a related title
	copyOf("unmatched", "u", nil)
	f.wantRelated(f.admin, "Anchor", "Other", "Unmatched")

	f.exec(`UPDATE items SET imdb_id = 'tt9' WHERE title = 'Unmatched' OR id = ?`, f.ids["Anchor"])
	f.wantRelated(f.admin, "Anchor", "Other", "unmatched")
}

func TestRelatedIsCapped(t *testing.T) {
	f := newHomeFx(t)
	g := []string{"Crime", "Drama"}
	f.movie("Anchor", mo{genres: g})
	for i := range HomeRowSize + 5 {
		f.movie(fmt.Sprintf("Film %02d", i), mo{genres: g})
	}
	if got := f.related(f.admin, "Anchor"); len(got) != HomeRowSize || got[0] != "Film 00" {
		t.Errorf("got %d titles starting %q, want %d", len(got), got[0], HomeRowSize)
	}
}

// A hidden title must not be guessable from the row: a restricted profile gets
// exactly the list, order included, that it would get if the title were not
// in the library.
func TestRelatedFollowsTheCallersAccess(t *testing.T) {
	f := newHomeFx(t)
	g := []string{"Crime", "Drama"}
	f.movie("Anchor", mo{year: 2000, genres: g, coll: 5, rating: "PG", tmdb: 1})
	for i := range HomeRowSize {
		f.movie(fmt.Sprintf("Family %02d", i), mo{year: 2000, genres: g, rating: "PG", imdb: 7})
	}
	f.movie("Only In 4K", mo{year: 2004, genres: g, coll: 5, rating: "PG", res: "4K"})
	f.movie("Rated R", mo{year: 2002, genres: g, coll: 5, rating: "R"})
	f.movie("Unrated", mo{year: 2003, genres: g, coll: 5})
	f.movie("Labelled", mo{year: 2001, genres: g, coll: 5, rating: "PG", labels: []string{"secret"}})

	kid, friend := f.related(f.kid, "Anchor"), f.related(f.friend, "Anchor")
	// f.kid has a PG ceiling; f.friend a 1080p limit and a denied label.
	if want := []string{"Labelled", "Only In 4K", "Family 00"}; !slices.Equal(kid[:3], want) || len(kid) != HomeRowSize {
		t.Errorf("kid's row = %d titles from %q, want %d from %q", len(kid), kid[:3], HomeRowSize, want)
	}
	if want := []string{"Rated R", "Unrated", "Family 00"}; !slices.Equal(friend[:3], want) || len(friend) != HomeRowSize {
		t.Errorf("1080p row = %d titles from %q, want %d from %q", len(friend), friend[:3], HomeRowSize, want)
	}
	// A title the caller may not see has no row to ask for.
	for _, hidden := range []string{"Rated R", "Unrated"} {
		if _, err := f.c.Related(context.Background(), f.kid, f.kidID, f.ids[hidden]); !errors.Is(err, ErrNotFound) {
			t.Errorf("kid asking about %s: %v, want ErrNotFound", hidden, err)
		}
	}
}
