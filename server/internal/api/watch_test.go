package api

import (
	"fmt"
	"strings"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/activity"
	"github.com/pete-builds/vcrx-media-server/server/internal/notify"
)

type exportBody struct {
	GeneratedAt int64                 `json:"generated_at"`
	Items       []activity.TitleWatch `json:"items"`
	Count       int                   `json:"count"`
}

// play runs one session through start and stop at pos (of 6,000,000 ms).
func (f *fixture) play(tok string, item int64, pos int64) {
	f.t.Helper()
	r := f.do("POST", "/api/v1/playback/sessions", tok, map[string]any{"item_id": item, "capabilities": tclCaps()})
	if r.code != 201 {
		f.t.Fatalf("start: %d %s", r.code, r.body)
	}
	var s struct {
		SessionID string `json:"session_id"`
	}
	r.json(f.t, &s)
	for _, ev := range []struct {
		typ string
		pos int64
	}{{"start", 0}, {"progress", pos}, {"stop", pos}} {
		r := f.do("POST", "/api/v1/playback/sessions/"+s.SessionID+"/events", tok,
			map[string]any{"type": ev.typ, "position_ms": ev.pos, "duration_ms": 6_000_000})
		if r.code != 204 {
			f.t.Fatalf("event %s: %d %s", ev.typ, r.code, r.body)
		}
	}
}

// A session that never said it played was not watched: a seek or a stop leaves
// what is kept about the title and the history alone, and says nothing stopped.
// Any report of playing counts, also when the start was lost.
func TestStopBeforeStartLeavesWatchAlone(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	var told []notify.Notice
	f.srv.Playback.Notify = func(n notify.Notice) { told = append(told, n) }
	f.play(f.adminTok, f.movieID, 5_700_000) // finished
	f.play(f.adminTok, f.episodeID, 600_000) // half way
	watch := func() (kept string) {
		t.Helper()
		if err := f.db.QueryRow(`SELECT group_concat(item_id || ':' || position_ms || ':' || played || ':' || last_played_at || ':' || updated_at)
			FROM (SELECT * FROM watch_state ORDER BY item_id)`).Scan(&kept); err != nil {
			t.Fatal(err)
		}
		return kept
	}
	listed := func() int {
		t.Helper()
		var h activity.History
		f.do("GET", "/api/v1/admin/activity/history", f.adminTok, nil).json(t, &h)
		return len(h.Sessions)
	}
	open := func(item int64) string {
		t.Helper()
		var s struct {
			SessionID string `json:"session_id"`
		}
		f.do("POST", "/api/v1/playback/sessions", f.adminTok, map[string]any{"item_id": item, "capabilities": tclCaps()}).json(t, &s)
		return s.SessionID
	}
	send := func(session, typ string, pos int64) {
		t.Helper()
		r := f.do("POST", "/api/v1/playback/sessions/"+session+"/events", f.adminTok,
			map[string]any{"type": typ, "position_ms": pos, "duration_ms": 6_000_000})
		if r.code != 204 {
			t.Fatalf("%s: %d %s", typ, r.code, r.body)
		}
	}
	before, notices, history := watch(), len(told), listed()
	time.Sleep(5 * time.Millisecond) // so a write would show in the times
	for _, item := range []int64{f.movieID, f.episodeID} {
		s := open(item)
		send(s, "seek", 200_000)
		send(s, "stop", 300_000)
		send(s, "stop", 300_000) // a retried stop is fine
		var state string
		if err := f.db.QueryRow(`SELECT state FROM playback_sessions WHERE id = ?`, s).Scan(&state); err != nil || state != "stopped" {
			t.Fatalf("the session is %q, %v", state, err)
		}
	}
	if after := watch(); after != before {
		t.Errorf("watch state changed:\n%s\n%s", before, after)
	}
	if n := listed(); n != history {
		t.Errorf("%d sessions in the history, want %d", n, history)
	}
	if len(told) != notices {
		t.Errorf("told of %v", told[notices:])
	}

	lost := open(f.episodeID)
	saved := func() (pos int64) {
		t.Helper()
		if err := f.db.QueryRow(`SELECT position_ms FROM watch_state WHERE item_id = ?`, f.episodeID).Scan(&pos); err != nil {
			t.Fatal(err)
		}
		return pos
	}
	send(lost, "progress", 900_000)
	if pos := saved(); pos != 900_000 {
		t.Errorf("after progress with no start: %d", pos)
	}
	send(lost, "stop", 960_000)
	if pos := saved(); pos != 960_000 {
		t.Errorf("after progress and stop with no start: %d", pos)
	}
	if n := listed(); n != history+1 {
		t.Errorf("%d sessions in the history, want %d", n, history+1)
	}
}

func TestItemHistoryEndpoint(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	f.play(f.adminTok, f.movieID, 5_700_000) // finished
	f.play(f.friendTok, f.episodeID, 600_000)

	var h activity.ItemHistory
	r := f.do("GET", fmt.Sprintf("/api/v1/admin/items/%d/history", f.movieID), f.adminTok, nil)
	r.json(t, &h)
	if r.code != 200 || h.Kind != "movie" || h.Plays != 1 || h.Users != 1 || len(h.Sessions) != 1 || *h.Sessions[0].Username != "pete" ||
		!h.Sessions[0].Watched || *h.Sessions[0].DeviceName != "Test TV" || h.Sessions[0].Decision != "direct_play" {
		t.Fatalf("movie history: %d %s", r.code, r.body)
	}
	// A show's history is its episodes'.
	r = f.do("GET", fmt.Sprintf("/api/v1/admin/items/%d/history", f.showID), f.adminTok, nil)
	r.json(t, &h)
	if r.code != 200 || h.Kind != "show" || h.Plays != 1 || len(h.Sessions) != 1 || *h.Sessions[0].ItemID != f.episodeID ||
		*h.Sessions[0].Username != "friend" {
		t.Fatalf("show history: %d %s", r.code, r.body)
	}
	r = f.do("GET", fmt.Sprintf("/api/v1/admin/items/%d/history", f.episodeID), f.adminTok, nil)
	r.json(t, &h)
	if r.code != 200 || h.Kind != "episode" || h.Plays != 1 {
		t.Fatalf("episode history: %d %s", r.code, r.body)
	}

	for _, id := range []int64{f.seasonID, 9999} {
		if r := f.do("GET", fmt.Sprintf("/api/v1/admin/items/%d/history", id), f.adminTok, nil); r.code != 404 {
			t.Fatalf("history for item %d: %d, want 404", id, r.code)
		}
	}
	// Admin only, and LAN only like the rest of /admin.
	path := fmt.Sprintf("/api/v1/admin/items/%d/history", f.movieID)
	if r := f.do("GET", path, f.friendTok, nil); r.code != 403 {
		t.Fatalf("friend reading item history: %d, want 403", r.code)
	}
	if r := f.do("GET", path, f.adminTok, nil, "RemoteAddr", "8.8.8.8:5555"); r.code != 403 {
		t.Fatalf("item history from a public IP: %d, want 403", r.code)
	}
}

func TestWatchExportEndpoint(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	now := time.Now().UnixMilli()
	var moviesLib int64
	if err := f.db.QueryRow(`SELECT library_id FROM items WHERE id = ?`, f.movieID).Scan(&moviesLib); err != nil {
		t.Fatal(err)
	}
	res, err := f.db.Exec(`INSERT INTO items (library_id, kind, group_key, title, sort_title, year, added_at, updated_at)
		VALUES (?, 'movie', 'meadow|2010', 'Quiet Meadow', 'Quiet Meadow', 2010, ?, ?)`, moviesLib, now, now)
	if err != nil {
		t.Fatal(err)
	}
	meadow, _ := res.LastInsertId()
	if _, err := f.db.Exec(`INSERT INTO media_versions (item_id, library_id, path, rel_path, size, mtime, added_at, updated_at)
		VALUES (?, ?, '/media/Movies/Quiet Meadow/meadow.mkv', 'meadow.mkv', 4096, 0, ?, ?)`, meadow, moviesLib, now, now); err != nil {
		t.Fatal(err)
	}
	f.play(f.adminTok, f.movieID, 5_700_000)
	f.play(f.friendTok, f.episodeID, 600_000)

	export := func(query string) (resp, exportBody) {
		t.Helper()
		r := f.do("GET", "/api/v1/admin/watch/export"+query, f.adminTok, nil)
		var b exportBody
		if r.code == 200 {
			r.json(t, &b)
		}
		return r, b
	}
	r, all := export("")
	byID := map[int64]activity.TitleWatch{}
	for _, x := range all.Items {
		byID[x.ItemID] = x
	}
	if r.code != 200 || !strings.HasPrefix(r.hdr.Get("Content-Type"), "application/json") || all.Count != 3 || len(all.Items) != 3 || all.GeneratedAt == 0 {
		t.Fatalf("export: %d %s", r.code, r.body)
	}
	film := byID[f.movieID]
	if film.Kind != "movie" || film.Library != "Movies" || len(film.Paths) != 2 || film.SizeBytes != 2*f.fileSize || film.LastPlayedAt == nil ||
		film.PlayCount != 1 || len(film.FinishedBy) != 1 || film.FinishedBy[0] != "pete" {
		t.Fatalf("The Film: %+v", film)
	}
	if m := byID[meadow]; m.Title != "Quiet Meadow" || m.LastPlayedAt != nil || m.PlayCount != 0 || m.FinishedBy == nil || len(m.FinishedBy) != 0 {
		t.Fatalf("never played: %+v", m)
	}
	// The show is rolled up from its one episode, which the friend has not finished.
	show := byID[f.showID]
	if show.Kind != "show" || show.EpisodesTotal == nil || *show.EpisodesTotal != 1 || *show.EpisodesWatched != 0 || show.LastPlayedAt == nil ||
		len(show.FinishedBy) != 0 || len(show.Paths) != 1 || show.SizeBytes != f.fileSize {
		t.Fatalf("show: %+v", show)
	}
	// The raw JSON carries null for a title never played, not a missing key or 0.
	if !strings.Contains(string(r.body), `"title":"Quiet Meadow","year":2010,`) || !strings.Contains(string(r.body), `"last_played_at":null`) {
		t.Fatalf("raw export: %s", r.body)
	}

	// Everything else was played just now; only the never-played title is stale.
	if _, b := export("?unplayed_days=1"); b.Count != 1 || b.Items[0].ItemID != meadow {
		t.Fatalf("unplayed_days=1: %+v", b)
	}
	if _, b := export("?unplayed_days=0"); b.Count != 3 {
		t.Fatalf("unplayed_days=0 is no filter: %+v", b)
	}
	var tvLib int64
	if err := f.db.QueryRow(`SELECT library_id FROM items WHERE id = ?`, f.showID).Scan(&tvLib); err != nil {
		t.Fatal(err)
	}
	if _, b := export(fmt.Sprintf("?library_id=%d", tvLib)); b.Count != 1 || b.Items[0].ItemID != f.showID {
		t.Fatalf("library_id: %+v", b)
	}
	if _, b := export(fmt.Sprintf("?library_id=%d&unplayed_days=1", tvLib)); b.Count != 0 || b.Items == nil {
		t.Fatalf("an empty export is an empty list: %+v", b)
	}
	for _, q := range []string{"?unplayed_days=-1", "?unplayed_days=soon", "?library_id=abc", "?library_id=0"} {
		if r, _ := export(q); r.code != 400 {
			t.Fatalf("%s: %d, want 400", q, r.code)
		}
	}
	if r, _ := export("?library_id=9999"); r.code != 404 {
		t.Fatalf("unknown library: %d, want 404", r.code)
	}

	if r := f.do("GET", "/api/v1/admin/watch/export", f.friendTok, nil); r.code != 403 {
		t.Fatalf("friend exporting: %d, want 403", r.code)
	}
	if r := f.do("GET", "/api/v1/admin/watch/export", f.adminTok, nil, "RemoteAddr", "8.8.8.8:5555"); r.code != 403 {
		t.Fatalf("export from a public IP: %d, want 403", r.code)
	}
	if r := f.do("GET", "/api/v1/admin/watch/export", "", nil); r.code != 401 {
		t.Fatalf("export signed out: %d, want 401", r.code)
	}
}

// A title finished on one device stays finished when a session that was already
// open elsewhere only pauses or stops, and becomes resumable again as soon as
// anyone really plays it.
func TestFinishSurvivesAnIdleSession(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	// The clock starts in the past, so a mark made by hand (on the real clock)
	// comes after the sessions it follows.
	clock := time.Now().Add(-time.Hour)
	f.srv.Playback.Now = func() time.Time { clock = clock.Add(time.Second); return clock }

	open := func(from ...int64) string {
		t.Helper()
		body := map[string]any{"item_id": f.movieID, "capabilities": tclCaps()}
		if len(from) > 0 {
			body["start_position_ms"] = from[0]
		}
		r := f.do("POST", "/api/v1/playback/sessions", f.adminTok, body)
		if r.code != 201 {
			t.Fatalf("start: %d %s", r.code, r.body)
		}
		var s struct {
			SessionID string `json:"session_id"`
		}
		r.json(t, &s)
		return s.SessionID
	}
	send := func(session, typ string, pos int64) {
		t.Helper()
		r := f.do("POST", "/api/v1/playback/sessions/"+session+"/events", f.adminTok,
			map[string]any{"type": typ, "position_ms": pos, "duration_ms": 6_000_000})
		if r.code != 204 {
			t.Fatalf("event %s: %d %s", typ, r.code, r.body)
		}
	}
	mark := func(played bool) {
		t.Helper()
		if r := f.do("PUT", fmt.Sprintf("/api/v1/items/%d/watched", f.movieID), f.adminTok, map[string]any{"played": played}); r.code != 204 {
			t.Fatalf("mark: %d %s", r.code, r.body)
		}
	}
	want := func(step string, played bool, pos int64) {
		t.Helper()
		var gotPlayed bool
		var gotPos int64
		if err := f.db.QueryRow(`SELECT played, position_ms FROM watch_state WHERE item_id = ?`, f.movieID).Scan(&gotPlayed, &gotPos); err != nil {
			t.Fatal(err)
		}
		if gotPlayed != played || gotPos != pos {
			t.Fatalf("%s: played=%v position=%d, want played=%v position=%d", step, gotPlayed, gotPos, played, pos)
		}
	}
	// paused opens a session on a fresh resume point and leaves it paused.
	paused := func() string {
		t.Helper()
		mark(false)
		s := open()
		send(s, "start", 0)
		send(s, "progress", 2_400_000)
		send(s, "pause", 2_400_000)
		return s
	}
	finishElsewhere := func() {
		t.Helper()
		s := open()
		send(s, "start", 0)
		send(s, "stop", 5_900_000)
		want("finish on the other device", true, 0)
	}

	tv := paused()
	finishElsewhere()
	// A hidden web page reports progress even while paused, and a paused
	// player's position may settle by a few milliseconds.
	send(tv, "progress", 2_400_000)
	send(tv, "pause", 2_400_000)
	send(tv, "stop", 2_400_200)
	want("idle session closed", true, 0)

	tv = paused()
	finishElsewhere()
	send(tv, "resume", 2_400_000)
	send(tv, "progress", 2_410_000)
	want("playing on after the finish", false, 2_410_000)
	send(tv, "stop", 2_410_000)
	want("then stopping", false, 2_410_000)

	paused()
	finishElsewhere()
	again := open()
	send(again, "start", 0)
	send(again, "progress", 600_000)
	send(again, "stop", 600_000)
	want("watching it again", false, 600_000)

	// Opened after the finish: its report counts even without moving.
	finishElsewhere()
	late := open(300_000)
	send(late, "start", 300_000)
	send(late, "stop", 300_000)
	want("new session, stopped where it opened", false, 300_000)

	tv = paused()
	mark(true)
	send(tv, "stop", 2_400_000)
	want("marked played while paused", true, 0)

	// Marking unplayed leaves no finish to protect.
	tv = paused()
	finishElsewhere()
	mark(false)
	send(tv, "stop", 2_400_000)
	want("marked unplayed while paused", false, 2_400_000)

	// A session's own finish does not stop it from going back.
	mark(false)
	own := open()
	send(own, "start", 0)
	send(own, "progress", 5_900_000)
	send(own, "seek", 1_200_000)
	want("seek back after finishing", false, 1_200_000)
}
