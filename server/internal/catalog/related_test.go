package catalog

import (
	"context"
	"database/sql"
	"database/sql/driver"
	"errors"
	"fmt"
	"slices"
	"strings"
	"sync/atomic"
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

// A film held twice is often matched in one library and not in the other.
func TestRelatedListsAHalfMatchedFilmOnce(t *testing.T) {
	g := []string{"Crime", "Drama"}
	ms := func(f *homeFx) int64 { return f.now.UnixMilli() }
	add := func(f *homeFx, lib int64, key, title string, year int, tmdb any, imdb string) {
		id := f.exec(`INSERT INTO items (library_id, kind, group_key, title, sort_title, year, tmdb_id, imdb_id, added_at, updated_at)
			VALUES (?, 'movie', ?, ?, ?, ?, ?, NULLIF(?, ''), ?, ?)`, lib, key, title, title, year, tmdb, imdb, ms(f), ms(f))
		f.version(id, lib, "1080p", ms(f))
		f.tags(id, mo{genres: g})
	}
	for _, unmatchedFirst := range []bool{false, true} {
		f := newHomeFx(t)
		f.movie("Anchor", mo{year: 2000, genres: g, tmdb: 1})
		second := f.exec(`INSERT INTO libraries (name, kind, root_path, created_at, updated_at) VALUES ('Second', 'movie', '/s', ?, ?)`, ms(f), ms(f))
		matched := func() { add(f, f.movies, "m", "Twice Held", 2000, 2, "") }
		unmatched := func() { add(f, second, "u", "TWICE HELD", 2000, nil, "") }
		if unmatchedFirst {
			unmatched()
			matched()
		} else {
			matched()
			unmatched()
		}
		// The matched copy is the one listed, whichever was added first.
		f.wantRelated(f.admin, "Anchor", "Twice Held")

		// Two films that only share a title and year both stay, and the
		// unmatched copy adds no third.
		add(f, f.movies, "r", "Twice Held ", 2001, 3, "")
		add(f, second, "r2", "Twice Held", 2000, 4, "")
		if got := f.related(f.admin, "Anchor"); len(got) != 3 || slices.Contains(got, "TWICE HELD") {
			t.Errorf("unmatched first %v: got %q, want the three matched films", unmatchedFirst, got)
		}
	}

	// An IMDb id the two share makes them one, as it does for the anchor.
	f := newHomeFx(t)
	f.movie("Anchor", mo{year: 2000, genres: g, tmdb: 1})
	add(f, f.movies, "a", "One Name", 2000, 2, "tt5")
	add(f, f.movies, "b", "Another Name", 2000, nil, "tt5")
	add(f, f.movies, "c", "Third Name", 2000, 3, "tt6")
	add(f, f.movies, "d", "Fourth Name", 2000, 4, "tt6")
	f.wantRelated(f.admin, "Anchor", "Fourth Name", "One Name")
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

// countedDB is f's database, counting its queries and those that rank by
// alikeCTE.
type countedDB struct {
	driver   driver.Driver
	dsn      string
	rankings atomic.Int32
	queries  atomic.Int32
}

func (d *countedDB) Connect(context.Context) (driver.Conn, error) {
	conn, err := d.driver.Open(d.dsn)
	if err != nil {
		return nil, err
	}
	return countedConn{conn, d}, nil
}

func (d *countedDB) Driver() driver.Driver { return d.driver }

type countedConn struct {
	driver.Conn
	db *countedDB
}

func (c countedConn) QueryContext(ctx context.Context, query string, args []driver.NamedValue) (driver.Rows, error) {
	c.db.queries.Add(1)
	if strings.Contains(query, alikeCTE) {
		c.db.rankings.Add(1)
	}
	return c.Conn.(driver.QueryerContext).QueryContext(ctx, query, args)
}

// A profile that may see little of the library must not have the ranking run
// again for each batch of titles it hides.
func TestRelatedRanksOnce(t *testing.T) {
	f := newHomeFx(t)
	g := []string{"Crime", "Drama"}
	f.movie("Anchor", mo{year: 2000, genres: g})
	for i := range 2*rankedPage + 50 {
		f.movie(fmt.Sprintf("Hidden %03d", i), mo{year: 2000, genres: g, res: "4K"})
	}
	f.movie("Visible", mo{year: 1950, genres: g})

	counted := f.countRankings()
	f.wantRelated(f.friend, "Anchor", "Visible")
	if n := counted.rankings.Load(); n != 1 {
		t.Errorf("ranked %d times, want once", n)
	}
}

// countRankings has f's catalog read through a connection that counts the
// rankings.
func (f *homeFx) countRankings() *countedDB {
	f.t.Helper()
	var file string
	if err := f.db.QueryRow(`SELECT file FROM pragma_database_list WHERE name = 'main'`).Scan(&file); err != nil {
		f.t.Fatal(err)
	}
	counted := &countedDB{driver: f.db.Driver(), dsn: "file:" + file}
	conn := sql.OpenDB(counted)
	f.t.Cleanup(func() { _ = conn.Close() })
	f.c.DB = conn
	return counted
}

// Because You Watched ranks the same way, so it must not run the ranking again
// either, and its row stays in rank order with the hidden titles left out.
func TestBecauseYouWatchedRanksOnce(t *testing.T) {
	f := newHomeFx(t)
	g := []string{"Crime", "Drama"}
	anchor := f.movie("Anchor", mo{genres: g})
	for i := range 2*rankedPage + 50 {
		f.movie(fmt.Sprintf("Hidden %03d", i), mo{genres: g, res: "4K", imdb: 8})
	}
	f.movie("Lower", mo{genres: g, imdb: 6})
	f.movie("Top", mo{genres: g, imdb: 9})
	f.movie("Middle", mo{genres: g, imdb: 7})

	counted := f.countRankings()
	r, err := f.c.HomeRowItems(context.Background(), f.friend, f.friendID, "because_you_watched:"+fmt.Sprint(anchor))
	if err != nil {
		t.Fatal(err)
	}
	var got []string
	for _, it := range r.Items {
		got = append(got, it.Title)
	}
	if want := []string{"Top", "Middle", "Lower"}; !slices.Equal(got, want) {
		t.Errorf("row = %q, want %q", got, want)
	}
	if n := counted.rankings.Load(); n != 1 {
		t.Errorf("ranked %d times, want once", n)
	}
}

// Two films with their own TMDb ids are two films, whatever they are called.
func TestRelatedKeepsANamesake(t *testing.T) {
	f := newHomeFx(t)
	g := []string{"Crime", "Drama"}
	f.movie("Anchor", mo{year: 2000, genres: g, tmdb: 1})
	ms := f.now.UnixMilli()
	id := f.exec(`INSERT INTO items (library_id, kind, group_key, title, sort_title, year, tmdb_id, added_at, updated_at)
		VALUES (?, 'movie', 'namesake', 'Anchor', 'Anchor', 2000, 2, ?, ?)`, f.movies, ms, ms)
	f.version(id, f.movies, "1080p", ms)
	f.tags(id, mo{genres: g})
	f.wantRelated(f.admin, "Anchor", "Anchor")
}

// Two films of a series from one year go by release date, not by name.
func TestRelatedSeriesByReleaseDate(t *testing.T) {
	f := newHomeFx(t)
	f.movie("Anchor", mo{year: 2000, coll: 5})
	f.movie("A Winter", mo{year: 2004, coll: 5, premiere: "2004-12-01"})
	f.movie("B Spring", mo{year: 2004, coll: 5, premiere: "2004-03-01"})
	f.wantRelated(f.admin, "Anchor", "B Spring", "A Winter")
}

// A director counts three shared genres, and a shared lead actor one.
func TestRelatedCountsDirectorsAndActors(t *testing.T) {
	f := newHomeFx(t)
	three, ana := []string{"Crime", "Drama", "Mystery"}, []string{"Ana Voss"}
	actors := func(title string, position int, names ...string) {
		for i, name := range names {
			f.exec(`INSERT INTO item_tags (item_id, kind, value, position) VALUES (?, 'actor', ?, ?)`, f.ids[title], name, position+i)
		}
	}
	f.movie("Anchor", mo{year: 2000, genres: three, directors: ana})
	actors("Anchor", 0, "Bo Lind", "Cy Marr")
	f.movie("Three Genres", mo{year: 2000, genres: three})
	f.movie("Director", mo{year: 1990, directors: ana})
	f.movie("Two Genres", mo{year: 2000, genres: three[:2]})
	f.movie("Two Actors", mo{year: 1980})
	actors("Two Actors", 0, "Bo Lind", "Cy Marr")
	f.movie("Small Parts", mo{year: 2000})
	actors("Small Parts", 8, "Bo Lind", "Cy Marr")
	f.wantRelated(f.admin, "Anchor", "Three Genres", "Director", "Two Genres", "Two Actors")
}

func TestRelatedHasNoRowForSeasonsAndEpisodes(t *testing.T) {
	f := newHomeFx(t)
	g := []string{"Crime", "Drama"}
	show, episodes := f.show("A Show", mo{genres: g}, []int{1}, []time.Duration{day})
	f.show("Other Show", mo{genres: g}, []int{1}, []time.Duration{day})
	var season int64
	if err := f.db.QueryRow(`SELECT id FROM items WHERE kind = 'season' AND parent_id = ?`, show).Scan(&season); err != nil {
		t.Fatal(err)
	}
	for _, id := range []int64{season, episodes[0][0]} {
		f.tags(id, mo{genres: g})
		items, err := f.c.Related(context.Background(), f.admin, f.admin.UserID, id)
		if err != nil || items == nil || len(items) != 0 {
			t.Errorf("item %d: %v, %v, want an empty list", id, items, err)
		}
	}
}
