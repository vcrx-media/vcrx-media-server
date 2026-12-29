package api

import (
	"bytes"
	"context"
	"fmt"
	"image"
	"image/jpeg"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"os"
	osexec "os/exec"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/remux"
)

const castOrigin = "https://receiver.example"

// castFixture is the friend directly playing the 1080p film.
type castFixture struct {
	*fixture
	session string
	later   atomic.Int64 // how far a test moved the tickets' clock
}

func newCastFixture(t *testing.T) *castFixture {
	t.Helper()
	f := &castFixture{fixture: newFixture(t)}
	f.session = f.open(f.friendTok, f.movieID, f.v1080)
	return f
}

// open starts a direct play and returns its session.
func (f *castFixture) open(tok string, item, version int64) string {
	f.t.Helper()
	r := f.do("POST", "/api/v1/playback/sessions", tok, map[string]any{"item_id": item, "version_id": version, "capabilities": tclCaps()})
	var s hlsSession
	r.json(f.t, &s)
	if r.code != 201 || s.Decision != "direct_play" {
		f.t.Fatalf("start: %d %s", r.code, r.body)
	}
	return s.SessionID
}

func (f *castFixture) mint(session, tok string, hdr ...string) (string, resp) {
	f.t.Helper()
	r := f.do("POST", "/api/v1/playback/sessions/"+session+"/cast", tok, nil, hdr...)
	var out struct {
		BaseURL string `json:"base_url"`
	}
	if r.code == 201 {
		r.json(f.t, &out)
	}
	return out.BaseURL, r
}

// ticket mints one that works.
func (f *castFixture) ticket(session, tok string) string {
	f.t.Helper()
	base, r := f.mint(session, tok)
	if r.code != 201 {
		f.t.Fatalf("ticket: %d %s", r.code, r.body)
	}
	if r := f.do("GET", base+"/file", "", nil); r.code != 200 || !bytes.Equal(r.body, content(10_000)) {
		f.t.Fatalf("a new ticket: %d, %d bytes", r.code, len(r.body))
	}
	return base
}

func (f *castFixture) refuses(what, base string) {
	f.t.Helper()
	if r := f.do("GET", base+"/file", "", nil); r.code != 404 {
		f.t.Errorf("%s: %d %.80s, want 404", what, r.code, r.body)
	}
}

func TestCastTicketEnds(t *testing.T) {
	t.Parallel()
	for what, end := range map[string]func(f *castFixture){
		"after it expires": func(f *castFixture) {
			f.srv.casts.now = func() time.Time { return time.Now().Add(castTicketLife) }
		},
		"after sign-out": func(f *castFixture) { f.do("POST", "/api/v1/auth/logout", f.friendTok, nil) },
		// The database gives a deleted sign-in's id to the next one.
		"after sign-out and a new sign-in": func(f *castFixture) {
			f.do("POST", "/api/v1/auth/logout", f.friendTok, nil)
			f.do("POST", "/api/v1/auth/logout", f.strangerTok, nil)
			f.login("friend", "friendpass1")
		},
		"after the account is disabled": func(f *castFixture) { f.set(`UPDATE users SET disabled = 1 WHERE username = 'friend'`) },
		"after the sign-in expires": func(f *castFixture) {
			f.set(`UPDATE auth_sessions SET expires_at = 1 WHERE user_id = (SELECT id FROM users WHERE username = 'friend')`)
		},
		"after the account loses the library": func(f *castFixture) { f.set(`DELETE FROM library_grants`) },
		"after a lower resolution limit":      func(f *castFixture) { f.set(`UPDATE user_policies SET max_resolution = '720p'`) },
		"after playback stops": func(f *castFixture) {
			f.do("POST", "/api/v1/playback/sessions/"+f.session+"/events", f.friendTok, map[string]any{"type": "stop", "position_ms": 1000})
		},
		"after an admin stops it": func(f *castFixture) {
			f.do("POST", "/api/v1/admin/activity/sessions/"+f.session+"/terminate", f.adminTok, nil)
		},
		"after the server restarts": func(f *castFixture) { f.srv.casts.all = nil },
	} {
		t.Run(what, func(t *testing.T) {
			t.Parallel()
			f := newCastFixture(t)
			base := f.ticket(f.session, f.friendTok)
			end(f)
			f.refuses(what, base)
		})
	}
}

func (f *castFixture) set(q string) {
	f.t.Helper()
	res, err := f.db.Exec(q)
	if err != nil {
		f.t.Fatal(err)
	}
	if n, _ := res.RowsAffected(); n == 0 {
		f.t.Fatalf("%s changed nothing", q)
	}
}

func TestCastOnlyOnTheHomeNetwork(t *testing.T) {
	t.Parallel()
	f := newCastFixture(t)
	base := f.ticket(f.session, f.friendTok)
	for _, from := range []string{"203.0.113.7:5000", "100.101.102.103:5000", "[2001:db8::7]:5000", "[fd7a:115c:a1e0::7]:5000"} {
		if r := f.do("GET", base+"/file", "", nil, "RemoteAddr", from); r.code != 403 || !strings.Contains(string(r.body), "lan_only") {
			t.Errorf("a ticket used from %s: %d %.80s", from, r.code, r.body)
		}
		if _, r := f.mint(f.session, f.friendTok, "RemoteAddr", from); r.code != 403 || !strings.Contains(string(r.body), "lan_only") {
			t.Errorf("a ticket asked for from %s: %d %.80s", from, r.code, r.body)
		}
	}
	// A proxy the server trusts passes on where the request came from.
	f.srv.TrustedProxies = []netip.Prefix{netip.MustParsePrefix("192.168.1.50/32")}
	if r := f.do("GET", base+"/file", "", nil, "X-Forwarded-For", "203.0.113.7"); r.code != 403 {
		t.Errorf("a ticket used through the proxy from outside: %d", r.code)
	}
}

// A ticket opens its own session and nothing beside it.
func TestCastTicketIsForOneSession(t *testing.T) {
	t.Parallel()
	f := newCastFixture(t)
	other := f.open(f.friendTok, f.episodeID, f.episodeVerID)
	base := f.ticket(f.session, f.friendTok)
	secret := strings.TrimPrefix(base, castPrefix)
	var sub int64
	if err := f.db.QueryRow(`SELECT id FROM media_streams WHERE version_id = ? AND kind = 'subtitle'`, f.v1080).Scan(&sub); err != nil {
		t.Fatal(err)
	}
	if r := f.do("GET", fmt.Sprintf("%s/subtitles/%d", base, sub), "", nil); r.code != 200 {
		t.Fatalf("its own subtitle: %d %s", r.code, r.body)
	}
	// The other session's ticket finds neither this film's subtitle nor its file.
	otherBase := f.ticket(other, f.friendTok)
	if r := f.do("GET", fmt.Sprintf("%s/subtitles/%d", otherBase, sub), "", nil); r.code != 404 {
		t.Errorf("another title's subtitle: %d", r.code)
	}
	// Naming another session, in the query or in the path, changes nothing.
	if _, err := f.db.Exec(`UPDATE playback_sessions SET ended_at = 1 WHERE id = ?`, f.session); err != nil {
		t.Fatal(err)
	}
	f.refuses("an ended session's ticket", base)
	f.refuses("with another session in the query", base+"/file?session="+other+"&x=")
	if r := f.do("GET", base+"/file?session="+other, "", nil); r.code != 404 {
		t.Errorf("a ticket used on another session: %d", r.code)
	}
	if r := f.do("GET", otherBase+"/file", "", nil); r.code != 200 {
		t.Errorf("the other session's own ticket: %d", r.code)
	}

	// It is not a sign-in, and a sign-in is not a ticket.
	otherSecret := strings.TrimPrefix(otherBase, castPrefix)
	for _, rt := range f.srv.Routes() {
		if rt.access == public || rt.access == castTicketOnly {
			continue
		}
		p := routeParam.ReplaceAllString(rt.Path, "1")
		if r := f.do(rt.Method, p, otherSecret, nil); r.code != 401 {
			t.Errorf("%s %s with a ticket as the sign-in: %d", rt.Method, rt.Path, r.code)
		}
	}
	for _, tk := range []string{f.friendTok, "x", secret + "x"} {
		f.refuses("a value that is not a ticket", castPrefix+tk)
	}
	for _, m := range []string{"POST", "PUT", "DELETE", "PATCH"} {
		if r := f.do(m, otherBase+"/file", "", nil); r.code < 400 {
			t.Errorf("%s: %d", m, r.code)
		}
	}
	if r := f.do("GET", otherBase+"/file", f.friendTok, nil, "Range", "bytes=5-9"); r.code != 206 || !bytes.Equal(r.body, content(10)[5:]) {
		t.Errorf("a range: %d %v", r.code, r.body)
	}
}

func TestWhoMayCast(t *testing.T) {
	t.Parallel()
	f := newCastFixture(t)
	if _, r := f.mint(f.session, f.adminTok); r.code != 404 {
		t.Errorf("another user's session: %d", r.code)
	}
	if _, r := f.mint(f.session, f.login("friend", "friendpass1")); r.code != 404 {
		t.Errorf("a session another sign-in started: %d", r.code)
	}
	if _, r := f.mint(f.session, ""); r.code != 401 {
		t.Errorf("signed out: %d", r.code)
	}
	lib := f.libraryID("Movies")
	for what, tok := range map[string]string{
		"an invited device": f.invite(map[string]any{"library_ids": []int64{lib}}).token,
		"a linked server":   f.linkServer(map[string]any{"library_ids": []int64{lib}}).token,
	} {
		id := f.open(tok, f.movieID, f.v1080)
		if _, r := f.mint(id, tok); r.code != 403 || !strings.Contains(string(r.body), "accounts_only") {
			t.Errorf("%s: %d %.80s", what, r.code, r.body)
		}
	}
	// A session keeps its newest tickets only.
	first := f.ticket(f.session, f.friendTok)
	var last string
	for i := range castTicketsPerSession {
		f.srv.casts.now = func() time.Time { return time.Now().Add(time.Duration(i+1) * time.Second) }
		last = f.ticket(f.session, f.friendTok)
	}
	f.refuses("the oldest of too many", first)
	if r := f.do("GET", last+"/file", "", nil); r.code != 200 {
		t.Errorf("the newest: %d", r.code)
	}
	f.do("POST", "/api/v1/playback/sessions/"+f.session+"/events", f.friendTok, map[string]any{"type": "stop", "position_ms": 1000})
	if _, r := f.mint(f.session, f.friendTok); r.code != 409 {
		t.Errorf("an ended session: %d", r.code)
	}
}

// Only a ticket's URLs may be read by a page from elsewhere.
func TestCastCORS(t *testing.T) {
	t.Parallel()
	f := newCastFixture(t)
	base := f.ticket(f.session, f.friendTok)
	allowed := func(r resp) string { return r.hdr.Get("Access-Control-Allow-Origin") }
	r := f.do("GET", base+"/file", "", nil, "Origin", castOrigin, "Range", "bytes=0-1")
	if r.code != 206 || allowed(r) != castOrigin || !strings.Contains(r.hdr.Get("Access-Control-Expose-Headers"), "Content-Range") ||
		r.hdr.Get("Access-Control-Allow-Credentials") != "" || r.hdr.Get("Referrer-Policy") != "no-referrer" || !strings.Contains(r.hdr.Get("Vary"), "Origin") {
		t.Errorf("the stream: %d %v", r.code, r.hdr)
	}
	r = f.do("OPTIONS", base+"/file", "", nil, "Origin", castOrigin, "Access-Control-Request-Headers", "range")
	if r.code != 204 || allowed(r) != castOrigin || !strings.Contains(r.hdr.Get("Access-Control-Allow-Headers"), "Range") {
		t.Errorf("preflight: %d %v", r.code, r.hdr)
	}
	if r := f.do("GET", castPrefix+"nope/file", "", nil, "Origin", castOrigin); r.code != 404 || allowed(r) != castOrigin {
		t.Errorf("a refusal: %d %v", r.code, r.hdr)
	}
	for _, rt := range f.srv.Routes() {
		if rt.access == castTicketOnly {
			continue
		}
		p := routeParam.ReplaceAllString(rt.Path, "1")
		for _, m := range []string{"OPTIONS", "GET"} {
			// A route of live events answers until its caller goes.
			ctx, cancel := context.WithTimeout(t.Context(), 2*time.Second)
			req := httptest.NewRequestWithContext(ctx, m, p, nil)
			req.RemoteAddr = "192.168.1.50:40000"
			req.Header.Set("Authorization", "Bearer "+f.friendTok)
			req.Header.Set("Origin", castOrigin)
			rec := httptest.NewRecorder()
			f.h.ServeHTTP(rec, req)
			cancel()
			if rec.Header().Get("Access-Control-Allow-Origin") != "" {
				t.Errorf("%s %s lets another site read it", m, rt.Path)
			}
		}
	}
}

func TestCastTicketIsNeverLogged(t *testing.T) {
	t.Parallel()
	f := newCastFixture(t)
	var logged bytes.Buffer
	f.srv.Log = slog.New(slog.NewTextHandler(&logged, &slog.HandlerOptions{Level: slog.LevelDebug}))
	base := f.ticket(f.session, f.friendTok)
	if err := os.Remove(f.path(f.v1080)); err != nil {
		t.Fatal(err)
	}
	secret := strings.TrimPrefix(base, castPrefix)
	for _, p := range []string{"/" + base + "/file", "/api//v1/cast/" + secret + "/file", castPrefix + "/" + secret + "/file",
		"/api/v1/x/../cast/" + secret + "/file", "/api/v1/./cast/" + secret + "/file", "/x/.." + base + "/file",
		castPrefix + "x/../" + secret + "/file", base + "//file", "/%61pi/v1/cast/" + secret + "/file", "/api/v1/cast%2F" + secret + "/file",
		"/api/v1/cast/%" + fmt.Sprintf("%02X", secret[0]) + secret[1:] + "/file", "/api/v1/%2563ast/" + secret + "/file",
		"/%2E%2E" + base + "/file", base, "/api/v1/CAST/" + secret, "/" + secret} {
		before := logged.Len()
		r := f.do("GET", p, "", nil)
		line := logged.String()[before:]
		if !strings.Contains(line, "path=") {
			t.Errorf("%s logged nothing, so this proves nothing", p)
		}
		if strings.Contains(line, secret[1:]) {
			t.Errorf("%s (answer %d, Location %q) is logged with the ticket: %s", p, r.code, r.hdr.Get("Location"), line)
		}
	}
	// Control: such a path does lead to the ticket's route.
	if r := f.do("GET", "/"+base+"/file", "", nil); r.code/100 != 3 || r.hdr.Get("Location") != base+"/file" {
		t.Errorf("a double slash: %d %v", r.code, r.hdr)
	}
	f.do("GET", base+"/file", "", nil)
	f.do("OPTIONS", base+"/file", "", nil)
	// A database that fails makes the handler log the request too.
	_ = f.db.Close()
	if r := f.do("GET", base+"/file", "", nil); r.code != 500 {
		t.Errorf("with the database gone: %d", r.code)
	}
	f.srv.recoverer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) { panic("test") })).
		ServeHTTP(httptest.NewRecorder(), httptest.NewRequest("GET", base+"/file", nil))
	out := logged.String()
	for _, want := range []string{"path=" + castPrefix + "-/file", "request failed", "panic"} {
		if !strings.Contains(out, want) {
			t.Errorf("the log has no %q, so this proves less: %s", want, out)
		}
	}
	if strings.Contains(out, strings.TrimPrefix(base, castPrefix)) {
		t.Errorf("the log holds the ticket: %s", out)
	}
}

func (f *castFixture) path(version int64) string {
	f.t.Helper()
	var p string
	if err := f.db.QueryRow(`SELECT path FROM media_versions WHERE id = ?`, version).Scan(&p); err != nil {
		f.t.Fatal(err)
	}
	return p
}

// slowTV reads an answer a little at a time and calls first at the first of it.
type slowTV struct {
	*httptest.ResponseRecorder
	first func()
	got   int
}

func (s *slowTV) Write(b []byte) (int, error) {
	if s.got == 0 {
		s.first()
	}
	s.got += len(b)
	time.Sleep(10 * time.Millisecond)
	return len(b), nil
}

// One answer can carry a whole film, so it is cut when the ticket ends under it.
func TestCastCutsAnOpenStream(t *testing.T) {
	t.Parallel()
	const size = 32 << 20
	for what, end := range map[string]func(f *castFixture){
		"sign-out":         func(f *castFixture) { f.do("POST", "/api/v1/auth/logout", f.friendTok, nil) },
		"a lost library":   func(f *castFixture) { f.set(`DELETE FROM library_grants`) },
		"playback's end":   func(f *castFixture) { f.set(`UPDATE playback_sessions SET ended_at = 1`) },
		"the ticket's end": func(f *castFixture) { f.later.Store(int64(castTicketLife)) },
	} {
		t.Run(what, func(t *testing.T) {
			t.Parallel()
			f := newCastFixture(t)
			f.srv.casts.now = func() time.Time { return time.Now().Add(time.Duration(f.later.Load())) }
			f.srv.casts.recheck = 5 * time.Millisecond
			base := f.ticket(f.session, f.friendTok)
			if err := os.Truncate(f.path(f.v1080), size); err != nil {
				t.Fatal(err)
			}
			req := httptest.NewRequest("GET", base+"/file", nil)
			req.RemoteAddr = "192.168.1.60:40000"
			tv := &slowTV{ResponseRecorder: httptest.NewRecorder(), first: func() { end(f) }}
			f.h.ServeHTTP(tv, req)
			if tv.got == 0 || tv.got >= size {
				t.Errorf("the TV got %d of %d bytes", tv.got, size)
			}
		})
	}
}

// The TV's reads keep a session open that the phone no longer reports on, and
// credit no watching.
func TestCastKeepsTheSessionOpen(t *testing.T) {
	t.Parallel()
	f := newCastFixture(t)
	base := f.ticket(f.session, f.friendTok)
	quiet := func() {
		f.set(`UPDATE playback_sessions SET last_event_at = last_event_at - 3600000`)
	}
	quiet()
	f.do("GET", base+"/file", "", nil)
	if n, err := f.srv.Playback.SweepStale(context.Background()); err != nil || n != 0 {
		t.Fatalf("swept %d sessions the TV is reading: %v", n, err)
	}
	quiet()
	if n, err := f.srv.Playback.SweepStale(context.Background()); err != nil || n != 1 {
		t.Fatalf("control: swept %d sessions, want 1: %v", n, err)
	}
	f.refuses("once swept", base)
}

// A converted stream, its segments and its subtitles, moved to where it starts.
func TestCastHLS(t *testing.T) {
	t.Parallel()
	ff, err1 := osexec.LookPath("ffmpeg")
	fp, err2 := osexec.LookPath("ffprobe")
	if err1 != nil || err2 != nil {
		t.Skip("ffmpeg or ffprobe not on PATH")
	}
	f := newCastFixture(t)
	withHLS(t, f.fixture, remux.New(ff, fp, 2, nil))
	p := f.path(f.v1080)
	if msg, err := osexec.Command(ff, "-nostdin", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=24:duration=20",
		"-f", "lavfi", "-i", "sine=duration=20", "-c:v", "libx264", "-g", "24", "-sc_threshold", "0", "-pix_fmt", "yuv420p",
		"-c:a", "ac3", "-y", p+".tmp.mkv").CombinedOutput(); err != nil {
		t.Skipf("fixture needs libx264 and ac3: %v %s", err, msg)
	}
	if err := os.Rename(p+".tmp.mkv", p); err != nil {
		t.Fatal(err)
	}
	f.set(fmt.Sprintf(`UPDATE media_versions SET video_codec = 'h264', video_profile = 'high', bit_depth = 8, duration_ms = 20000 WHERE id = %d`, f.v1080))
	f.set(fmt.Sprintf(`UPDATE media_streams SET codec = 'ac3' WHERE kind = 'audio' AND version_id = %d`, f.v1080))
	var sess hlsSession
	f.do("POST", "/api/v1/playback/sessions", f.friendTok, map[string]any{"item_id": f.movieID, "version_id": f.v1080, "capabilities": safariCaps()}).json(t, &sess)
	_, u, r := f.seekHLS(t, sess, f.friendTok, "position_ms=0")
	if r.code != 200 || sess.Stream.Protocol != "hls" {
		t.Fatalf("seek: %d %s %+v", r.code, r.body, sess)
	}
	base, r := f.mint(sess.SessionID, f.friendTok)
	if r.code != 201 {
		t.Fatalf("ticket: %d %s", r.code, r.body)
	}
	// The phone swaps the session's own path for the ticket's.
	cast := base + strings.TrimPrefix(u, "/api/v1/playback/sessions/"+sess.SessionID)
	pl := f.do("GET", cast, "", nil, "Origin", castOrigin)
	if pl.code != 200 || pl.hdr.Get("Access-Control-Allow-Origin") != castOrigin || strings.Contains(string(pl.body), "/api/") {
		t.Fatalf("playlist: %d %v %s", pl.code, pl.hdr, pl.body)
	}
	uris, _ := segmentsOf(t, string(pl.body))
	for _, seg := range uris[:2] {
		if r := f.do("GET", strings.TrimSuffix(cast, "index.m3u8")+seg, "", nil, "Origin", castOrigin); r.code != 200 || len(r.body) == 0 ||
			r.hdr.Get("Access-Control-Allow-Origin") != castOrigin {
			t.Errorf("segment %s: %d %v", seg, r.code, r.hdr)
		}
	}
	if r := f.do("GET", base+"/file", "", nil); r.code != 404 {
		t.Errorf("the file of a converted session: %d", r.code)
	}
	var sub int64
	if err := f.db.QueryRow(`SELECT id FROM media_streams WHERE version_id = ? AND kind = 'subtitle'`, f.v1080).Scan(&sub); err != nil {
		t.Fatal(err)
	}
	for start, want := range map[string]string{"0": "00:01.000 --> 00:02.000", "500": "00:00:00.500 --> 00:00:01.500"} {
		r := f.do("GET", fmt.Sprintf("%s/subtitles/%d?start_ms=%s", base, sub, start), "", nil)
		if r.code != 200 || !strings.HasPrefix(r.hdr.Get("Content-Type"), "text/vtt") || !strings.Contains(string(r.body), want) {
			t.Errorf("subtitles from %s ms: %d %s, want %s", start, r.code, r.body, want)
		}
	}
}

// A trailer's session names no title: its ticket shows its film's pictures, to
// someone who may see the film.
func TestCastArtworkOfATrailer(t *testing.T) {
	t.Parallel()
	f := newExtraFixture(t)
	src := filepath.Join(f.root, "poster.jpg")
	out, err := os.Create(src)
	if err != nil {
		t.Fatal(err)
	}
	if err := jpeg.Encode(out, image.NewRGBA(image.Rect(0, 0, 60, 90)), nil); err != nil {
		t.Fatal(err)
	}
	_ = out.Close()
	if _, err := f.db.Exec(`INSERT INTO artwork (item_id, kind, source, source_path, updated_at) VALUES (?, 'poster', 'local', ?, 0)`, f.movieID, src); err != nil {
		t.Fatal(err)
	}
	c := &castFixture{fixture: f.fixture}
	c.session = c.open(c.friendTok, c.movieID, c.v1080)
	var s hlsSession
	f.do("POST", "/api/v1/playback/sessions", f.friendTok, map[string]any{"extra_id": f.trailer, "capabilities": tclCaps()}).json(t, &s)
	film := c.ticket(c.session, c.friendTok)
	trailer, _ := c.mint(s.SessionID, c.friendTok)
	for what, base := range map[string]string{"the film": film, "its trailer": trailer} {
		if r := f.do("GET", base+"/artwork/poster", "", nil); r.code != 200 || len(r.body) == 0 {
			t.Errorf("%s: %d %.80s", what, r.code, r.body)
		}
	}
	if _, err := f.db.Exec(`UPDATE item_extras SET missing_since = 1 WHERE id = ?`, f.trailer); err != nil {
		t.Fatal(err)
	}
	if r := f.do("GET", trailer+"/artwork/poster", "", nil); r.code != 404 {
		t.Errorf("a trailer that is gone: %d", r.code)
	}
}
