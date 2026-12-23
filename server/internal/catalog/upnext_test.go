package catalog

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"slices"
	"testing"
	"time"
)

// Continue Watching holds the next film of each series you have started, among
// the titles in progress by date. It was a row of its own, Up Next, which
// mostly held one film (Pete, 2026-12-22).
func TestContinueWatchingNextFilms(t *testing.T) {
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
	// second is next, and only it (one per series). A second copy of the
	// first film (the same TMDb id, as another edition would be) is not next.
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
	// Echo: the next film is in progress, so it is there once and the series
	// offers nothing more (not the film after it either).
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
	if got := titles(rowByID(rows, "continue_watching")); !slices.Equal(got, []string{"Cove Two", "Bolt Two", "Echo Two", "Fern Three", "Arc Two"}) {
		t.Fatalf("friend's Continue Watching = %v", got)
	}
	if ids := rowIDs(rows); slices.Contains(ids, "up_next_movies") {
		t.Errorf("Up Next is still a row: %v", ids)
	}

	// The kid's one title is a row of its own, and never the R-rated film.
	if got := titles(rowByID(f.home(f.kid), "continue_watching")); !slices.Equal(got, []string{"Gale Three"}) {
		t.Errorf("kid's Continue Watching = %v", got)
	}
	// The control: with no ceiling, the films hidden above are the next ones.
	f.watched(f.adminID, galeOne, 1*day)
	f.watched(f.adminID, hushOne, 2*day)
	if got := titles(rowByID(f.home(f.admin), "continue_watching")); !slices.Equal(got, []string{"Gale Two", "Hush Two"}) {
		t.Errorf("admin's Continue Watching = %v", got)
	}

	// Finishing the last film of a series ends it.
	f.watched(f.friendID, f.ids["Bolt Two"], 0)
	if got := titles(rowByID(f.home(f.friend), "continue_watching")); !slices.Equal(got, []string{"Cove Two", "Echo Two", "Fern Three", "Arc Two"}) {
		t.Errorf("after finishing Bolt Two = %v", got)
	}
}

// The next films' rules: a series ages out, Remove from Continue
// Watching dismisses it, any copy of a film counts, a film marked watched
// ranks by when it was marked, and a library page gets its own rows.
func TestNextFilmsRules(t *testing.T) {
	f := newHomeFx(t)
	ctx := context.Background()
	film := func(title string, coll, tmdb int64, year int) int64 {
		return f.movie(title, mo{coll: coll, tmdb: tmdb, year: year})
	}
	// A second movie library, as a 4K shelf would be; the friend may see it.
	ms := f.now.UnixMilli()
	shelf := f.exec(`INSERT INTO libraries (name, kind, root_path, created_at, updated_at) VALUES ('Shelf', 'movie', '/s', ?, ?)`, ms, ms)
	onShelf := func(item int64) int64 {
		f.exec(`UPDATE items SET library_id = ? WHERE id = ?`, shelf, item)
		f.exec(`UPDATE media_versions SET library_id = ? WHERE item_id = ?`, shelf, item)
		return item
	}
	friend := f.friend
	friend.LibraryIDs = append([]int64{shelf}, friend.LibraryIDs...)
	inProgress := func(item int64, ago time.Duration) {
		at := f.now.Add(-ago).UnixMilli()
		f.exec(`INSERT INTO watch_state (user_id, item_id, position_ms, last_played_at, updated_at) VALUES (?, ?, 600000, ?, ?)`, f.friendID, item, at, at)
	}
	// Continue Watching less the films in progress below: the next films.
	nextFilms := func(row string) []string {
		t.Helper()
		next := func(r *HomeRow) []string {
			return slices.DeleteFunc(titles(r), func(s string) bool { return s == "Mire Two 4K" || s == "Nook Two 4K" || s == "Vale Two" })
		}
		if row == "" {
			return next(rowByID(f.home(friend), "continue_watching"))
		}
		r, err := f.c.HomeRowItems(ctx, friend, f.friendID, row)
		if err != nil {
			t.Fatalf("%s: %v", row, err)
		}
		return next(&r)
	}

	// Kiln: finished 400 days ago, past the window.
	f.watched(f.friendID, film("Kiln One", 10, 0, 2001), 400*day)
	film("Kiln Two", 10, 0, 2003)
	// Lark: finished 300 days ago, inside it.
	f.watched(f.friendID, film("Lark One", 20, 0, 2001), 300*day)
	film("Lark Two", 20, 0, 2003)
	// Mire: the sequel on both shelves, the second copy (higher id) started.
	f.watched(f.friendID, film("Mire One", 30, 0, 2001), 20*day)
	film("Mire Two", 30, 3002, 2003)
	inProgress(onShelf(film("Mire Two 4K", 30, 3002, 2003)), 19*day)
	film("Mire Three", 30, 0, 2005)
	// Nook: the same, the first copy (lower id) started.
	f.watched(f.friendID, film("Nook One", 40, 0, 2001), 21*day)
	inProgress(onShelf(film("Nook Two 4K", 40, 4002, 2003)), 19*day)
	film("Nook Two", 40, 4002, 2003)
	film("Nook Three", 40, 0, 2005)
	// Oak: the sequel finished in its second copy, Pine in its first.
	f.watched(f.friendID, film("Oak One", 50, 0, 2001), 30*day)
	film("Oak Two", 50, 5002, 2003)
	f.watched(f.friendID, onShelf(film("Oak Two 4K", 50, 5002, 2003)), 22*day)
	film("Oak Three", 50, 0, 2005)
	f.watched(f.friendID, film("Pine One", 60, 0, 2001), 30*day)
	f.watched(f.friendID, onShelf(film("Pine Two 4K", 60, 6002, 2003)), 23*day)
	film("Pine Two", 60, 6002, 2003)
	film("Pine Three", 60, 0, 2005)
	// Quay: the sequel on both shelves, nothing of it started.
	f.watched(f.friendID, film("Quay One", 70, 0, 2001), 24*day)
	film("Quay Two", 70, 7002, 2003)
	onShelf(film("Quay Two 4K", 70, 7002, 2003))
	// Sand: the sequel's started copy is 4K only, which the friend may no
	// longer play, so it is not in their Continue Watching: the copy they
	// may play is next.
	f.watched(f.friendID, film("Sand One", 90, 0, 2001), 25*day)
	film("Sand Two", 90, 9002, 2003)
	inProgress(f.movie("Sand Two UHD", mo{coll: 90, tmdb: 9002, year: 2003, res: "4K"}), 19*day)
	// Tusk: the next film is in the movie library, a later one only on the
	// shelf. The shelf's row must not skip ahead to it.
	f.watched(f.friendID, film("Tusk One", 100, 0, 2001), 26*day)
	film("Tusk Two", 100, 0, 2003)
	film("Tusk Three", 100, 0, 2005)
	onShelf(film("Tusk Four", 100, 0, 2007))
	// Vale: the next film is in progress in the movie library and a later one
	// is on the shelf: the series offers nothing anywhere.
	f.watched(f.friendID, film("Vale One", 110, 0, 2001), 27*day)
	inProgress(film("Vale Two", 110, 0, 2003), 19*day)
	onShelf(film("Vale Three", 110, 0, 2005))
	// Wren: the sequel was finished in a copy whose collection was never
	// filled in (only its TMDb id matches), so the third film is next.
	f.watched(f.friendID, film("Wren One", 120, 0, 2001), 28*day)
	film("Wren Two", 120, 12002, 2003)
	f.watched(f.friendID, onShelf(film("Wren Two Shelf", 0, 12002, 2003)), 29*day)
	film("Wren Three", 120, 0, 2005)
	// Rill: paused 200 days ago, marked watched now (SetWatched keeps the
	// old last_played_at), so its series is the most recent.
	rill := film("Rill One", 80, 0, 2001)
	inProgress(rill, 200*day)
	if err := f.c.SetWatched(ctx, friend, f.friendID, rill, true, f.now.UnixMilli()); err != nil {
		t.Fatal(err)
	}
	film("Rill Two", 80, 0, 2003)

	if got := nextFilms(""); !slices.Equal(got, []string{"Rill Two", "Oak Three", "Pine Three", "Quay Two", "Sand Two", "Tusk Two", "Wren Three", "Lark Two"}) {
		t.Fatalf("next films = %v", got)
	}
	// A library's own row offers its own copy.
	if got := nextFilms("continue_watching:" + fmt.Sprint(shelf)); !slices.Equal(got, []string{"Quay Two 4K"}) {
		t.Errorf("the shelf's next films = %v", got)
	}
	if got := nextFilms("continue_watching:" + fmt.Sprint(f.movies)); !slices.Equal(got, []string{"Rill Two", "Oak Three", "Pine Three", "Quay Two", "Sand Two", "Tusk Two", "Wren Three", "Lark Two"}) {
		t.Errorf("the movie library's next films = %v", got)
	}

	// Remove from Continue Watching on Rill Two (never started) dismisses the
	// series, which stays away until another film of it is finished.
	if err := f.c.ClearProgress(ctx, friend, f.friendID, f.ids["Rill Two"], f.now.UnixMilli()); err != nil {
		t.Fatal(err)
	}
	if got := nextFilms(""); slices.Contains(got, "Rill Two") {
		t.Errorf("a dismissed series is back: %v", got)
	}
	f.now = f.now.Add(time.Hour)
	f.watched(f.friendID, film("Rill Zero", 80, 0, 1999), 0)
	if got := nextFilms(""); len(got) == 0 || got[0] != "Rill Two" {
		t.Errorf("finishing another film of the series brings it back: %v", got)
	}
}

// Marking many series watched at once dates all their next films now: they take
// at most half the row, so an older paused film stays on it.
func TestNextFilmsLeaveRoomForPausedTitles(t *testing.T) {
	f := newHomeFx(t)
	at := f.now.Add(-30 * day).UnixMilli()
	f.exec(`INSERT INTO watch_state (user_id, item_id, position_ms, last_played_at, updated_at) VALUES (?, ?, 600000, ?, ?)`,
		f.friendID, f.movie("Paused Film", mo{}), at, at)
	for k := range int64(continueRowSize + 5) {
		f.watched(f.friendID, f.movie(fmt.Sprintf("Series %d One", k), mo{coll: 100 + k, year: 2001}), 0)
		f.movie(fmt.Sprintf("Series %d Two", k), mo{coll: 100 + k, year: 2003})
	}
	got := titles(rowByID(f.home(f.friend), "continue_watching"))
	if len(got) != maxNextFilms+1 || got[len(got)-1] != "Paused Film" {
		t.Errorf("Continue Watching = %v", got)
	}
}

// Home's personal rows narrowed to one library come through the row route,
// filtered before the row's limit, so a paused film is not lost behind the
// episodes of a binge.
func TestPersonalRowsForALibrary(t *testing.T) {
	f := newHomeFx(t)
	ctx := context.Background()
	paused := f.movie("Paused Film", mo{})
	_, eps := f.show("Long Show", mo{}, []int{21}, []time.Duration{30 * day})
	pause := func(item int64, ago time.Duration) {
		at := f.now.Add(-ago).UnixMilli()
		f.exec(`INSERT INTO watch_state (user_id, item_id, position_ms, last_played_at, updated_at) VALUES (?, ?, 600000, ?, ?)`, f.friendID, item, at, at)
	}
	pause(paused, 2*day)
	for k, ep := range eps[0] {
		pause(ep, time.Duration(k)*time.Minute)
	}
	if got := titles(rowByID(f.home(f.friend), "continue_watching")); slices.Contains(got, "Paused Film") || len(got) != 20 {
		t.Fatalf("control: Home's Continue Watching = %v", got)
	}
	r, err := f.c.HomeRowItems(ctx, f.friend, f.friendID, "continue_watching:"+fmt.Sprint(f.movies))
	if err != nil || !slices.Equal(titles(&r), []string{"Paused Film"}) || r.SeeAll {
		t.Errorf("the movie library's Continue Watching = %v, %v", titles(&r), err)
	}
	// No library, a library they may not see, or none at all: not found.
	for _, id := range []string{"continue_watching", "up_next_movies", "continue_watching:999", "continue_watching:x"} {
		if _, err := f.c.HomeRowItems(ctx, f.friend, f.friendID, id); !errors.Is(err, ErrNotFound) {
			t.Errorf("%s: %v", id, err)
		}
	}
	other := f.friend
	other.LibraryIDs = []int64{f.tv}
	if _, err := f.c.HomeRowItems(ctx, other, f.friendID, "continue_watching:"+fmt.Sprint(f.movies)); !errors.Is(err, ErrNotFound) {
		t.Errorf("an ungranted library's row: %v", err)
	}
}

// A layout saved before a row existed (Recently Added Movies here) gets it
// right after the row before it, Continue Watching, wherever the viewer put that, not at the bottom. Stored as an
// older server stored it: SetHomeLayout now always stores every slot.
func TestANewSlotJoinsASavedLayoutAfterItsNeighbour(t *testing.T) {
	f := newHomeFx(t)
	ctx := context.Background()
	store := func(user int64, entries []LayoutEntry) {
		t.Helper()
		key := serverLayoutKey
		if user > 0 {
			key = userLayoutKey(user)
		}
		b, _ := json.Marshal(entries)
		if _, err := f.c.DB.ExecContext(ctx, `INSERT INTO settings (key, value, updated_at) VALUES (?, ?, 0)
			ON CONFLICT (key) DO UPDATE SET value = excluded.value`, key, string(b)); err != nil {
			t.Fatal(err)
		}
	}
	var saved []LayoutEntry
	for _, s := range HomeSlots {
		if s.Key != "recently_added_movies" {
			saved = append(saved, LayoutEntry{s.Key, true})
		}
	}
	// Continue Watching moved third, as Customize Home saves every row, and a
	// row since retired (Up Next Movies), which is dropped.
	saved[0], saved[1], saved[2] = saved[1], saved[2], saved[0]
	saved = append(saved, LayoutEntry{"up_next_movies", true})
	for _, user := range []int64{f.friendID, 0} {
		store(user, saved)
	}
	for _, user := range []int64{f.friendID, f.kidID} {
		l, err := f.c.HomeLayout(ctx, user)
		if err != nil {
			t.Fatal(err)
		}
		var keys []string
		for _, r := range l.Rows {
			keys = append(keys, r.Key)
		}
		want := []string{"recently_added_tv", "seasonal", "continue_watching", "recently_added_movies", "new_seasons"}
		if !slices.Equal(keys[:5], want) || len(keys) != len(HomeSlots) || !l.Rows[3].Enabled {
			t.Errorf("user %d's layout (%s) = %v", user, l.Source, keys)
		}
	}
	// Two slots side by side, both new to a saved layout (Recently Added Movies
	// and TV here): the second follows the first, not the end.
	var two []LayoutEntry
	for _, s := range HomeSlots {
		if s.Key != "recently_added_movies" && s.Key != "recently_added_tv" {
			two = append(two, LayoutEntry{s.Key, true})
		}
	}
	two[0], two[1] = two[1], two[0]
	store(f.friendID, two)
	l, err := f.c.HomeLayout(ctx, f.friendID)
	if err != nil {
		t.Fatal(err)
	}
	var keys []string
	for _, r := range l.Rows {
		keys = append(keys, r.Key)
	}
	if want := []string{"seasonal", "continue_watching", "recently_added_movies", "recently_added_tv", "new_seasons"}; !slices.Equal(keys[:5], want) || len(keys) != len(HomeSlots) {
		t.Errorf("two new slots: %v", keys)
	}
}
