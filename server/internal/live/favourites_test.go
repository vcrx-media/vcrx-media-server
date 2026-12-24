package live

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"testing"
	"time"
)

// addUser makes a users row, as an account, profile or invited device is.
func addUser(t *testing.T, conn *sql.DB, name string) int64 {
	t.Helper()
	res, err := conn.Exec(`INSERT INTO users (username, display_name, password_hash, created_at, updated_at) VALUES (?, ?, '', 0, 0)`, name, name)
	if err != nil {
		t.Fatal(err)
	}
	id, _ := res.LastInsertId()
	return id
}

// lineup syncs a playlist of the named channels, numbered in order, and
// returns their ids by name.
func lineup(t *testing.T, s *Store, src int64, chans ...string) map[string]int64 {
	t.Helper()
	ctx := context.Background()
	var entries []Entry
	for i, n := range chans {
		entries = append(entries, Entry{Name: n, TvgID: n, Number: fmt.Sprint(i + 1), URL: "https://s.example/" + n + ".m3u8"})
	}
	if err := s.Sync(ctx, src, entries); err != nil {
		t.Fatal(err)
	}
	all, err := s.AllChannels(ctx)
	if err != nil {
		t.Fatal(err)
	}
	ids := map[string]int64{}
	for _, c := range all {
		ids[c.Name] = c.ID
	}
	return ids
}

func TestFavouritesArePerPersonAndSurviveARefresh(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	conn := newDB(t)
	s := &Store{DB: conn}
	src, err := s.EnsureSource(ctx, "Free", "https://playlists.example/free.m3u", "")
	if err != nil {
		t.Fatal(err)
	}
	ids := lineup(t, s, src, "News", "Weather", "Cooking", "Sports")
	pete, kid := addUser(t, conn, "pete"), addUser(t, conn, "kid")

	for _, n := range []string{"Sports", "News", "Cooking"} {
		if err := s.SetFavourite(ctx, pete, ids[n], true, true); err != nil {
			t.Fatal(err)
		}
	}
	// Twice is once.
	if err := s.SetFavourite(ctx, pete, ids["News"], true, true); err != nil {
		t.Fatal(err)
	}
	if err := s.SetFavourite(ctx, kid, ids["Weather"], true, true); err != nil {
		t.Fatal(err)
	}
	got, _ := s.Favourites(ctx, pete, true)
	if names(got) != "News,Cooking,Sports" {
		t.Errorf("pete's favourites %q, want his three in channel order", names(got))
	}
	if got, _ := s.Favourites(ctx, kid, true); names(got) != "Weather" {
		t.Errorf("the kid's favourites %q, want only their own", names(got))
	}
	if err := s.SetFavourite(ctx, pete, ids["Cooking"], false, true); err != nil {
		t.Fatal(err)
	}
	if got, _ := s.Favourites(ctx, pete, true); names(got) != "News,Sports" {
		t.Errorf("after unfavouriting Cooking: %q", names(got))
	}

	// A refresh renames and renumbers but keeps the channels: favourites stay.
	if err := s.Sync(ctx, src, []Entry{
		{Name: "News Now", TvgID: "News", Number: "7", URL: "https://cdn.example/news.m3u8"},
		{Name: "Weather", TvgID: "Weather", Number: "2", URL: "https://s.example/Weather.m3u8"},
		{Name: "Sports", TvgID: "Sports", Number: "4", URL: "https://s.example/Sports.m3u8"},
	}); err != nil {
		t.Fatal(err)
	}
	if got, _ := s.Favourites(ctx, pete, true); names(got) != "Sports,News Now" {
		t.Errorf("after a refresh: %q, want both, in the new numbers' order", names(got))
	}
	// Sports leaves the playlist and News is turned off: both drop out, quietly.
	off := false
	if err := s.Update(ctx, ids["News"], ChannelUpdate{Enabled: &off}); err != nil {
		t.Fatal(err)
	}
	if err := s.Sync(ctx, src, []Entry{{Name: "News Now", TvgID: "News", Number: "7", URL: "https://cdn.example/news.m3u8"}}); err != nil {
		t.Fatal(err)
	}
	if got, err := s.Favourites(ctx, pete, true); err != nil || len(got) != 0 {
		t.Errorf("gone and disabled favourites: %q %v, want none and no error", names(got), err)
	}
	// Without the grant: nothing listed, nothing changed.
	if got, _ := s.Favourites(ctx, kid, false); len(got) != 0 {
		t.Errorf("without the grant: %q", names(got))
	}
	if err := s.SetFavourite(ctx, kid, ids["Weather"], false, false); !errors.Is(err, ErrNotFound) {
		t.Errorf("unfavourite without the grant: %v, want ErrNotFound", err)
	}
	// A channel that cannot be watched cannot be made a favourite.
	if err := s.SetFavourite(ctx, kid, ids["Sports"], true, true); !errors.Is(err, ErrNotFound) {
		t.Errorf("favourite a gone channel: %v, want ErrNotFound", err)
	}
	if err := s.SetFavourite(ctx, kid, 9999, true, true); !errors.Is(err, ErrNotFound) {
		t.Errorf("favourite no channel: %v, want ErrNotFound", err)
	}
}

func TestRecentIsNewestFirstCappedAndPerPerson(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	conn := newDB(t)
	clock := time.Date(2026, 12, 10, 20, 0, 0, 0, time.UTC)
	s := &Store{DB: conn, Now: func() time.Time { return clock }}
	src, err := s.EnsureSource(ctx, "Free", "https://playlists.example/free.m3u", "")
	if err != nil {
		t.Fatal(err)
	}
	var chans []string
	for i := range RecentLimit + 5 {
		chans = append(chans, fmt.Sprintf("C%02d", i))
	}
	ids := lineup(t, s, src, chans...)
	pete, kid := addUser(t, conn, "pete"), addUser(t, conn, "kid")
	watch := func(user int64, name string) {
		t.Helper()
		clock = clock.Add(time.Minute)
		if err := s.RecordWatched(ctx, user, ids[name]); err != nil {
			t.Fatal(err)
		}
	}
	for _, n := range chans {
		watch(pete, n)
	}
	watch(kid, "C00")
	// C05 again: it moves to the front rather than appearing twice.
	watch(pete, "C05")
	got, _ := s.Recent(ctx, pete, true)
	if len(got) != RecentLimit {
		t.Fatalf("%d recent channels, want the newest %d", len(got), RecentLimit)
	}
	if got[0].Name != "C05" || got[1].Name != "C24" || got[RecentLimit-1].Name != "C06" {
		t.Errorf("recent %q: want C05, then C24 down to C06 (C00 to C04 fell off)", names(got))
	}
	var rows int
	if err := conn.QueryRow(`SELECT COUNT(*) FROM live_recent WHERE user_id = ?`, pete).Scan(&rows); err != nil || rows != RecentLimit {
		t.Errorf("%d rows kept for pete, want %d", rows, RecentLimit)
	}
	if got, _ := s.Recent(ctx, kid, true); names(got) != "C00" {
		t.Errorf("the kid's recent %q, want only their own", names(got))
	}
	if got, _ := s.Recent(ctx, kid, false); len(got) != 0 {
		t.Errorf("without the grant: %q", names(got))
	}
	// A channel gone from the playlist drops out; the rest stay, in order.
	var keep []Entry
	for i, n := range chans {
		if n != "C24" {
			keep = append(keep, Entry{Name: n, TvgID: n, Number: fmt.Sprint(i + 1), URL: "https://s.example/" + n + ".m3u8"})
		}
	}
	if err := s.Sync(ctx, src, keep); err != nil {
		t.Fatal(err)
	}
	got, err = s.Recent(ctx, pete, true)
	if err != nil || len(got) != RecentLimit-1 || got[0].Name != "C05" || got[1].Name != "C23" {
		t.Errorf("after C24 left the playlist: %q %v", names(got), err)
	}
}

func TestARemovedProviderTakesFavouritesAndRecentsWithIt(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	conn := newDB(t)
	s := &Store{DB: conn}
	r := &Refresher{Store: s, Log: quiet}
	if err := r.Register(ctx); err != nil {
		t.Fatal(err)
	}
	src, err := s.addProvider(ctx, "Added", "https://playlists.example/a.m3u", "", 0)
	if err != nil {
		t.Fatal(err)
	}
	ids := lineup(t, s, src, "News")
	pete := addUser(t, conn, "pete")
	if err := s.SetFavourite(ctx, pete, ids["News"], true, true); err != nil {
		t.Fatal(err)
	}
	if err := s.RecordWatched(ctx, pete, ids["News"]); err != nil {
		t.Fatal(err)
	}
	if _, err := r.Remove(ctx, src); err != nil {
		t.Fatal(err)
	}
	for _, table := range []string{"live_favourites", "live_recent"} {
		var n int
		if err := conn.QueryRow(`SELECT COUNT(*) FROM ` + table).Scan(&n); err != nil || n != 0 {
			t.Errorf("%s keeps %d rows of a removed provider's channel (%v)", table, n, err)
		}
	}
}

// #197: a channel without a tvg-id is keyed by its stream URL. When a
// provider changes a password or host, every URL changes: the channel keeps
// its row, so its id and favourites, when its name picks it out. Two
// channels with one name are left alone (no guess between them).
func TestChannelsWithoutTvgIDSurviveANewStreamURL(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	conn := newDB(t)
	s := &Store{DB: conn}
	src, err := s.EnsureSource(ctx, "Xtream", "https://playlists.example/x.m3u", "")
	if err != nil {
		t.Fatal(err)
	}
	read := func(pass string) map[string]int64 {
		t.Helper()
		if err := s.Sync(ctx, src, []Entry{
			{Name: "Local 5", URL: "https://x.example/" + pass + "/5.ts"},
			{Name: "Twin", URL: "https://x.example/" + pass + "/a.ts"},
			{Name: "Twin", URL: "https://x.example/" + pass + "/b.ts"},
			{Name: "Tagged", TvgID: "tag", URL: "https://x.example/" + pass + "/t.ts"},
		}); err != nil {
			t.Fatal(err)
		}
		all, err := s.Channels(ctx, true)
		if err != nil {
			t.Fatal(err)
		}
		ids := map[string]int64{}
		for _, c := range all {
			ids[c.Name] += c.ID // the twins' ids summed: changes if either changes
		}
		return ids
	}
	before := read("old-pass")
	pete := addUser(t, conn, "pete")
	if err := s.SetFavourite(ctx, pete, before["Local 5"], true, true); err != nil {
		t.Fatal(err)
	}
	after := read("new-pass")
	if after["Local 5"] != before["Local 5"] || after["Tagged"] != before["Tagged"] {
		t.Errorf("ids before %v, after %v: Local 5 and Tagged should keep theirs", before, after)
	}
	if after["Twin"] == before["Twin"] {
		t.Errorf("the two Twins kept their ids (%v): with one name for two, none should be guessed", after["Twin"])
	}
	if got, _ := s.Favourites(ctx, pete, true); names(got) != "Local 5" {
		t.Errorf("favourites after the new password: %q", names(got))
	}
}

// Gone rows are never deleted, so after one move each name has an old gone
// row beside its current one. The next move must still carry the current row.
func TestASecondNewStreamURLKeepsTheCurrentChannel(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	s := &Store{DB: newDB(t)}
	src, err := s.EnsureSource(ctx, "Xtream", "https://playlists.example/x.m3u", "")
	if err != nil {
		t.Fatal(err)
	}
	read := func(pass string) {
		t.Helper()
		if err := s.Sync(ctx, src, []Entry{{Name: "Local 5", URL: "https://x.example/" + pass + "/5.ts"}}); err != nil {
			t.Fatal(err)
		}
	}
	read("current")
	// The row a move left behind before moves were carried over.
	if _, err := s.DB.ExecContext(ctx, `INSERT INTO channels (source_id, source_key, name, stream_url, gone, added_at, updated_at)
		SELECT source_id, 'url:older', name, 'https://x.example/older/5.ts', 1, 0, 0 FROM channels`); err != nil {
		t.Fatal(err)
	}
	if _, err := s.DB.ExecContext(ctx, `UPDATE channels SET enabled = 0 WHERE gone = 0`); err != nil {
		t.Fatal(err)
	}
	read("next")
	if got, err := s.Channels(ctx, true); err != nil || len(got) != 0 {
		t.Errorf("a channel the admin turned off came back after the URL changed: %+v, %v", got, err)
	}
}
