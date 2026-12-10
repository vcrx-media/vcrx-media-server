package catalog

import (
	"context"
	"errors"
	"slices"
	"testing"
	"time"
)

// Up Next for films (Pete, 2026-12-10: the Movies tab "needs to show continue
// watching, up next"): the next film of each series you have started.
func TestUpNextMovies(t *testing.T) {
	f := newHomeFx(t)
	film := func(title string, coll int64, year int, o mo) int64 {
		o.coll, o.year = coll, year
		return f.movie(title, o)
	}
	inProgress := func(user, item int64, ago time.Duration) {
		at := f.now.Add(-ago).UnixMilli()
		f.exec(`INSERT INTO watch_state (user_id, item_id, position_ms, last_played_at, updated_at) VALUES (?, ?, 600000, ?, ?)`, user, item, at, at)
	}
	// Arc: added out of release order, so neither id nor insertion order
	// gives the answer. The friend finished the first and the third: the
	// second is next, and only it (one per series). A copy of the first film
	// in 4K (the same TMDb id, as another library would hold it) is not next.
	film("Arc Four", 10, 2007, mo{})
	film("Arc Two", 10, 2003, mo{})
	arcOne := film("Arc One", 10, 2001, mo{tmdb: 1001})
	arcThree := film("Arc Three", 10, 2005, mo{})
	film("Arc One Again", 10, 2001, mo{tmdb: 1001})
	f.watched(f.friendID, arcOne, 5*day)
	f.watched(f.friendID, arcThree, 4*day)
	// Bolt: finished most recently, so first.
	f.watched(f.friendID, film("Bolt One", 20, 2010, mo{}), 1*day)
	film("Bolt Two", 20, 2012, mo{})
	// Cove: the second film started, none finished, so not a series of
	// theirs yet: the first film is not offered.
	film("Cove One", 30, 2010, mo{})
	inProgress(f.friendID, film("Cove Two", 30, 2012, mo{}), 1*day)
	// Dawn: never touched.
	film("Dawn One", 40, 2010, mo{})
	film("Dawn Two", 40, 2012, mo{})
	// Echo: the next film is in progress, so it is in Continue Watching and
	// the series offers nothing here (not the film after it either).
	f.watched(f.friendID, film("Echo One", 50, 2010, mo{}), 2*day)
	inProgress(f.friendID, film("Echo Two", 50, 2012, mo{}), 2*day)
	film("Echo Three", 50, 2014, mo{})
	// Fern: the finished film was reclaimed (it still counts) and the second
	// is gone from the disk too (never offered): the third is next.
	fernOne := film("Fern One", 60, 2010, mo{})
	fernTwo := film("Fern Two", 60, 2012, mo{})
	film("Fern Three", 60, 2014, mo{})
	f.watched(f.friendID, fernOne, 3*day)
	f.exec(`UPDATE items SET missing_since = 1 WHERE id IN (?, ?)`, fernOne, fernTwo)
	// Gale: the kid (PG) finished the G-rated first film; the second is R.
	galeOne := film("Gale One", 70, 2010, mo{rating: "G"})
	film("Gale Two", 70, 2012, mo{rating: "R"})
	film("Gale Three", 70, 2014, mo{rating: "PG"})
	f.watched(f.kidID, galeOne, 1*day)
	// Hush: the friend finished the first; the rest is 4K only or labelled
	// secret, both hidden from them.
	hushOne := film("Hush One", 80, 2010, mo{})
	film("Hush Two", 80, 2012, mo{res: "4K"})
	film("Hush Three", 80, 2014, mo{labels: []string{"secret"}})
	f.watched(f.friendID, hushOne, 6*day)

	rows := f.home(f.friend)
	up := rowByID(rows, "up_next_movies")
	if got := titles(up); !slices.Equal(got, []string{"Bolt Two", "Fern Three", "Arc Two"}) {
		t.Fatalf("friend's Up Next = %v", got)
	}
	// Three titles are under Home's minimum, and it shows anyway, right
	// after Continue Watching, with no See all.
	if ids := rowIDs(rows); len(ids) < 2 || ids[0] != "continue_watching" || ids[1] != "up_next_movies" {
		t.Errorf("row order = %v", ids)
	}
	if up.SeeAll || up.Title != "Up Next" {
		t.Errorf("row = %q, see all %v", up.Title, up.SeeAll)
	}
	if _, err := f.c.HomeRowItems(context.Background(), f.friend, f.friendID, "up_next_movies"); !errors.Is(err, ErrNotFound) {
		t.Errorf("See all Up Next: %v", err)
	}

	// The kid's one title is a row of its own, and never the R-rated film.
	if got := titles(rowByID(f.home(f.kid), "up_next_movies")); !slices.Equal(got, []string{"Gale Three"}) {
		t.Errorf("kid's Up Next = %v", got)
	}
	// The control: with no ceiling, the films hidden above are the next ones.
	f.watched(f.adminID, galeOne, 1*day)
	f.watched(f.adminID, hushOne, 2*day)
	if got := titles(rowByID(f.home(f.admin), "up_next_movies")); !slices.Equal(got, []string{"Gale Two", "Hush Two"}) {
		t.Errorf("admin's Up Next = %v", got)
	}

	// Finishing the last film of a series ends it.
	f.watched(f.friendID, f.ids["Bolt Two"], 0)
	if got := titles(rowByID(f.home(f.friend), "up_next_movies")); !slices.Equal(got, []string{"Fern Three", "Arc Two"}) {
		t.Errorf("after finishing Bolt Two = %v", got)
	}
}
