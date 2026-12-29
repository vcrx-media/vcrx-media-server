package catalog

import (
	"context"
	"slices"
	"strings"
	"testing"

	"github.com/pete-builds/vcrx-media-server/server/internal/db/dbtest"
)

// page is one screen's worth of catalog work, asked for by the friend: an
// account with limits has the slowest queries.
type page struct {
	name string
	// run answers with how many titles the page holds, and fills is how many
	// it must hold on guardLibrary: its limit. A page with no limit has 0.
	run   func() (int, error)
	fills int
	// statements is the most it may run on guardLibrary, and allocs the most
	// memory allocations it may make: about double today's, which vary a little.
	statements int
	allocs     float64
	// scans are what it may read from end to end, by the name its query uses;
	// homeScans and itemScans say why.
	scans []string
}

// guardLibrary is small enough for the race detector. fillPages makes it fill
// every page.
var guardLibrary = librarySize{films: 200, shows: 60, plays: 600}

// fillPages gives every film one genre and one director in common, and every
// show another title to search for: by chance only a few titles would match
// what pages asks for, and a page with a few hides what each title costs.
func fillPages(f *homeFx) {
	f.t.Helper()
	for _, q := range []string{
		`INSERT OR IGNORE INTO item_tags (item_id, kind, value, position) SELECT id, 'genre', 'Drama', 9 FROM items WHERE kind = 'movie'`,
		`INSERT OR IGNORE INTO item_tags (item_id, kind, value, position) SELECT id, 'director', 'Director 0', 9 FROM items WHERE kind = 'movie'`,
		// Shows, because their cards cost more than a film's.
		`UPDATE items SET original_title = 'Show 12' WHERE kind = 'show'`,
	} {
		if _, err := f.db.Exec(q); err != nil {
			f.t.Fatal(err)
		}
	}
}

// Everything a page may read from end to end. The names without a table are
// steps of a query (a WITH), already narrowed to a few rows. Anything new in a
// plan needs an index, or a line here that says why not.
var (
	homeScans = []string{
		// A few dozen rows.
		"collections", "libraries", "users",
		// item_ratings: the top rated rows rank every title.
		"r",
		// Titles like the one watched.
		"m",
		// The caller's own history.
		"finished", "started", "touched", "watched",
	}
	// collection_items has no index by title. Its key is read instead of the
	// table, and it holds a few thousand rows at most.
	itemScans = []string{"ci"}
)

func pages(f *homeFx) []page {
	ctx, p := context.Background(), f.friend
	one := func(kind string) (id int64) {
		if err := f.db.QueryRow(`SELECT id FROM items WHERE kind = ? AND id NOT IN (SELECT item_id FROM item_labels) LIMIT 1 OFFSET 40`, kind).Scan(&id); err != nil {
			f.t.Fatal(err)
		}
		return id
	}
	list := func(lib int64, q ListQuery) func() (int, error) {
		return func() (int, error) { got, _, err := f.c.LibraryItems(ctx, p, p.UserID, lib, q); return len(got), err }
	}
	item := func(id int64) func() (int, error) {
		return func() (int, error) { _, err := f.c.Item(ctx, p, p.UserID, id); return 0, err }
	}
	film, show, episode := one("movie"), one("show"), one("episode")
	return []page{
		{"home", func() (int, error) { _, err := f.c.Home(ctx, p, p.UserID); return 0, err }, 0, 140, 40000, homeScans},
		{"films_10", list(f.movies, ListQuery{Limit: 10}), 10, 7, 1100, nil},
		{"films_100", list(f.movies, ListQuery{Limit: 100}), 100, 7, 6200, nil},
		{"films_100_by_date_added", list(f.movies, ListQuery{Limit: 100, Sort: "added"}), 100, 7, 6200, nil},
		{"films_100_unwatched_of_a_genre", list(f.movies, ListQuery{Limit: 100, Genre: "Drama", Unwatched: true}), 100, 7, 6200, nil},
		// The same for 50 shows as for 10: the counts on the cards are not asked
		// for show by show.
		{"shows_10", list(f.tv, ListQuery{Limit: 10}), 10, 9, 1400, nil},
		{"shows_50", list(f.tv, ListQuery{Limit: 50}), 50, 9, 4400, nil},
		{"library_filters", func() (int, error) { _, err := f.c.LibraryFilters(ctx, p, f.movies); return 0, err }, 0, 2, 400, nil},
		{"search", func() (int, error) { got, err := f.c.Search(ctx, p, p.UserID, "12", 50); return len(got), err }, 50, 9, 3000, nil},
		{"film_page", item(film), 0, 13, 1200, itemScans},
		{"show_page", item(show), 0, 17, 1700, itemScans},
		{"episode_page", item(episode), 0, 18, 1700, itemScans},
		{"related_titles", func() (int, error) { got, err := f.c.Related(ctx, p, p.UserID, film); return len(got), err }, HomeRowSize, 10, 3000, []string{"m"}},
	}
}

func (f *homeFx) record() *dbtest.Recorder {
	conn, rec := dbtest.Record(f.t, f.db)
	f.c.DB = conn
	return rec
}

// How much a page asks of the database, in numbers that are the same on every
// machine: statements, tables read from end to end, and memory allocations.
// docs/PERFORMANCE.md has the times.
func TestPagesStayCheap(t *testing.T) {
	f := newHomeFx(t)
	seedLibrary(t, f, guardLibrary)
	fillPages(f)
	plain := f.c.DB
	rec := f.record()
	recorded := f.c.DB
	for _, p := range pages(f) {
		t.Run(p.name, func(t *testing.T) {
			var titles int
			var err error
			f.c.DB = recorded
			run := rec.During(func() { titles, err = p.run() })
			if err != nil {
				t.Fatal(err)
			}
			if titles != p.fills {
				t.Fatalf("%d titles, want %d: a page that is not full hides what each title costs", titles, p.fills)
			}
			if len(run) == 0 {
				t.Fatal("no statement was recorded: this test checks nothing")
			}
			if len(run) > p.statements {
				t.Errorf("%d statements, want at most %d", len(run), p.statements)
			}
			for _, s := range run {
				for _, line := range rec.Plan(t, s) {
					name, isScan := strings.CutPrefix(line, "SCAN ")
					if name, _, _ = strings.Cut(name, " "); isScan && !slices.Contains(p.scans, name) {
						t.Errorf("reads all of %s (%s) in\n%s", name, line, s.SQL)
					}
				}
			}
			f.c.DB = plain
			if n := testing.AllocsPerRun(1, func() { _, _ = p.run() }); n > p.allocs {
				t.Errorf("%.0f allocations, want at most %.0f", n, p.allocs)
			}
		})
	}
}

// The same pages on the large library, for docs/PERFORMANCE.md:
//
//	go test ./internal/catalog -run '^$' -bench LargeLibrary -benchtime 20x
func BenchmarkLargeLibrary(b *testing.B) {
	f := newHomeFx(b)
	seedLibrary(b, f, largeLibrary)
	for _, p := range pages(f) {
		b.Run(p.name, func(b *testing.B) {
			b.ReportAllocs()
			for b.Loop() {
				if _, err := p.run(); err != nil {
					b.Fatal(err)
				}
			}
		})
	}
}
