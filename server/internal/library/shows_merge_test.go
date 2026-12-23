package library

import (
	"context"
	"slices"
	"strings"
	"testing"
)

// Every title here is invented: the repo is public.

// splitShow is one long-running show whose later releases carry the year they
// aired, which name grouping files as three shows.
var splitShow = map[string]string{
	"Tidewater.S30E01.Low.Ebb.1080p.WEB.h264-VCRXTEST.mkv":         "",
	"Tidewater.S34E01.Spring.Tide.1080p.WEB.h264-VCRXTEST.mkv":     "",
	"Tidewater.2003.S30E01.1080p.WEB-DL.AAC2.0.H.264-VCRXTEST.mkv": "",
	"Tidewater.2003.S30E02.1080p.WEB-DL.AAC2.0.H.264-VCRXTEST.mkv": "",
	"Tidewater.2011.S38E16.1080p.WEB-DL.AAC2.0.H.264-VCRXTEST.mkv": "",
}

// matchShows records the same confident TMDb match for every show.
func (e *env) matchShows(reason string) {
	e.t.Helper()
	e.exec(`UPDATE items SET tmdb_id = 900 WHERE kind = 'show'`)
	e.exec(`INSERT INTO tmdb_state (item_id, status, tmdb_id, match_key, written, reason, checked_at)
		SELECT id, 'matched', 900, '', '{}', ?, 0 FROM items WHERE kind = 'show'`, reason)
}

func (e *env) episodes() []string {
	e.t.Helper()
	return e.strs(`SELECT sh.title || ' ' || IFNULL(sh.year, '-') || ' ' || ep.season_number || 'x' || ep.episode_number || ' [' ||
			(SELECT COUNT(*) FROM media_versions v WHERE v.item_id = ep.id AND v.missing_since IS NULL) || ']'
		FROM items ep JOIN items se ON se.id = ep.parent_id JOIN items sh ON sh.id = se.parent_id
		WHERE ep.kind = 'episode' ORDER BY sh.id, ep.season_number, ep.episode_number`)
}

func TestSplitShowIsMergedAndSticks(t *testing.T) {
	e := newEnv(t, KindShow, "folder", splitShow)
	e.scan(Options{})
	if n := e.count(`SELECT COUNT(*) FROM items WHERE kind = 'show'`); n != 3 {
		t.Fatalf("shows before the merge = %d, want 3", n)
	}
	// The yearless show is the oldest here, as it was in the library this came from.
	yearless := e.id(`SELECT id FROM items WHERE kind = 'show' AND year IS NULL`)
	e.matchShows("picked by the year a season aired")
	e.exec(`UPDATE items SET locked_fields = '["poster"]' WHERE id = ?`, yearless)
	pete := e.user("pete")
	dupe := e.id(`SELECT ep.id FROM items ep JOIN items se ON se.id = ep.parent_id JOIN items sh ON sh.id = se.parent_id
		WHERE sh.year = 2003 AND ep.episode_number = 1`)
	alone := e.id(`SELECT ep.id FROM items ep JOIN items se ON se.id = ep.parent_id JOIN items sh ON sh.id = se.parent_id WHERE sh.year = 2011`)
	e.exec(`INSERT INTO watch_state (user_id, item_id, position_ms, played, play_count, updated_at) VALUES (?, ?, 0, 1, 1, 5), (?, ?, 700, 0, 0, 5)`,
		pete, dupe, pete, alone)

	rep, err := MergeByTMDb(context.Background(), e.db, 0)
	if err != nil || rep.Merged != 2 {
		t.Fatalf("MergeByTMDb = %+v, %v; want 2 merged", rep, err)
	}
	want := []string{"Tidewater - 30x1 [2]", "Tidewater - 30x2 [1]", "Tidewater - 34x1 [1]", "Tidewater - 38x16 [1]"}
	if got := e.episodes(); !slices.Equal(got, want) {
		t.Fatalf("episodes after the merge = %q, want %q", got, want)
	}
	if got := e.strs(`SELECT ep.season_number || 'x' || ep.episode_number || ':' || w.played || ',' || w.position_ms
		FROM watch_state w JOIN items ep ON ep.id = w.item_id ORDER BY ep.season_number`); !slices.Equal(got, []string{"30x1:1,0", "38x16:0,700"}) {
		t.Fatalf("watch state after the merge = %q", got)
	}
	if n := e.count(`SELECT COUNT(*) FROM items WHERE kind = 'show' AND id <> ?`, yearless); n != 0 {
		t.Fatalf("%d other shows left", n)
	}

	before := e.digest()
	e.scan(Options{})
	if after := e.digest(); after != before {
		t.Fatalf("rescan undid or changed the merge:\n%s\nwas\n%s", after, before)
	}
	// A new episode under a merged name joins the show, and a scan that sees
	// only that name does not rename the show after it.
	fresh := "Tidewater.2011.S38E17.1080p.WEB-DL.AAC2.0.H.264-VCRXTEST.mkv"
	e.write(map[string]string{fresh: ""})
	e.scan(Options{SubPath: fresh})
	if got := e.episodes(); !slices.Equal(got, append(want, "Tidewater - 38x17 [1]")) {
		t.Fatalf("episodes after a new file = %q", got)
	}
}

// Popularity is a guess between namesakes, and an unrecorded reason may be one.
func TestGuessedShowsAreNotMerged(t *testing.T) {
	for _, reason := range []string{"picked by popularity", "picked by seasons and episodes on disk and popularity",
		"kept from an earlier match, perhaps picked by popularity", ""} {
		e := newEnv(t, KindShow, "folder", splitShow)
		e.scan(Options{})
		e.matchShows(reason)
		before := e.everything()
		rep, err := MergeByTMDb(context.Background(), e.db, 0)
		if err != nil || rep.Merged != 0 || e.everything() != before {
			t.Errorf("reason %q: merged %+v, %v", reason, rep, err)
		}
	}
}

// One episode rated differently keeps the shows apart: merged, its file would
// be judged by the other copy's rating.
func TestShowsWithDifferentAccessStayApart(t *testing.T) {
	e := newEnv(t, KindShow, "folder", splitShow)
	e.scan(Options{})
	e.matchShows("only result with this title and year")
	e.exec(`UPDATE items SET content_rating = 'TV-MA' WHERE kind = 'episode' AND episode_number = 1 AND season_number = 30
		AND parent_id IN (SELECT se.id FROM items se JOIN items sh ON sh.id = se.parent_id WHERE sh.year = 2003)`)
	rep, err := MergeByTMDb(context.Background(), e.db, 0)
	if err != nil || rep.Merged != 1 || len(rep.Apart) != 1 || !strings.Contains(rep.Apart[0], "TV-MA") {
		t.Fatalf("MergeByTMDb = %+v, %v; want one merged and one apart for TV-MA", rep, err)
	}
}

// A series can be called what an extras folder is called.
func TestShowNamedExtras(t *testing.T) {
	e := newEnv(t, KindShow, "folder", map[string]string{
		"Extras/Season 1/Extras - S01E01 - Opening Day.mkv": "",
		"Shorts/Shorts.S01E01.1080p.WEB.h264-VCRXTEST.mkv":  "",
		"Trailers/Coming Soon.mkv":                          "",
		"Tin Lantern/Season 1/Tin Lantern S01E01.mkv":       "",
		"Tin Lantern/Extras/Making Of.mkv":                  "",
	})
	e.scan(Options{})
	want := []string{"Extras", "Shorts", "Tin Lantern"}
	if got := e.strs(`SELECT title FROM items WHERE kind = 'show' ORDER BY title`); !slices.Equal(got, want) {
		t.Fatalf("shows = %q, want %q", got, want)
	}
	if got := e.strs(`SELECT title FROM item_extras`); !slices.Equal(got, []string{"Making Of"}) {
		t.Fatalf("extras = %q", got)
	}
	// Sonarr's webhook scans just the show's folder.
	e.write(map[string]string{"Extras/Season 1/Extras - S01E02 - Second Day.mkv": ""})
	if run := e.scan(Options{SubPath: "Extras"}); run.Added != 1 || run.Seen != 2 {
		t.Fatalf("targeted scan = %+v", run)
	}
}
