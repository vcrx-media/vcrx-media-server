package api

import (
	"fmt"
	"net/http/httptest"
	"os"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/preroll"
)

// Activity's stream count is what deploy.sh asks before it restarts the
// server, so every kind of stream must be in it, not only those with a
// playback session row: a live channel, podcast and Live Music Archive audio,
// a friend's server's title, a file sent outside a session, a DLNA file.
// Players fetch in pieces (HLS segments, a track into a buffer), so a stream
// with no session row counts for unlistedGrace after its last request.

// nowCount is Activity's stream_count and other_streams, as the admin.
func nowCount(t *testing.T, f *fixture) (streams, other int) {
	t.Helper()
	var now struct {
		StreamCount  int `json:"stream_count"`
		OtherStreams int `json:"other_streams"`
	}
	r := f.do("GET", "/api/v1/admin/activity/now", f.adminTok, nil)
	if r.code != 200 {
		t.Fatalf("activity now: %d %s", r.code, r.body)
	}
	r.json(t, &now)
	return now.StreamCount, now.OtherStreams
}

// testClock lets a test move the stream count's clock on.
type testClock struct {
	mu sync.Mutex
	t  time.Time
}

func (c *testClock) now() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.t
}

func (c *testClock) advance(d time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.t = c.t.Add(d)
}

func withStreamClock(f *fixture) *testClock {
	c := &testClock{t: time.Unix(1_800_000_000, 0)}
	f.srv.unlisted.now = c.now
	return c
}

// probeWriter records Activity's count the first time a body is written,
// which is while the stream is being sent.
type probeWriter struct {
	*httptest.ResponseRecorder
	probe                func()
	probed               bool
	streams, otherCounts int
}

func (p *probeWriter) Write(b []byte) (int, error) {
	if !p.probed {
		p.probed = true
		p.probe()
	}
	return p.ResponseRecorder.Write(b)
}

// countWhileSending sends method path as tok on f and returns the response
// code and Activity's counts while the body was being sent (-1, -1 if no
// body was written).
func countWhileSending(t *testing.T, f *fixture, method, path, tok string, hdr ...string) (code, streams, other int) {
	t.Helper()
	req := httptest.NewRequest(method, path, nil)
	req.RemoteAddr = "192.168.1.50:40000"
	req.Header.Set("Authorization", "Bearer "+tok)
	for i := 0; i+1 < len(hdr); i += 2 {
		req.Header.Set(hdr[i], hdr[i+1])
	}
	w := &probeWriter{ResponseRecorder: httptest.NewRecorder(), streams: -1, otherCounts: -1}
	w.probe = func() { w.streams, w.otherCounts = nowCount(t, f) }
	f.h.ServeHTTP(w, req)
	return w.Code, w.streams, w.otherCounts
}

// checkUnlisted plays path twice as tok: it counts once while sent, still
// once between the two requests and after them, and not once unlistedGrace
// has passed.
func checkUnlisted(t *testing.T, f *fixture, name, path, tok string) {
	t.Helper()
	clock := withStreamClock(f)
	if code, n, other := countWhileSending(t, f, "GET", path, tok); code/100 != 2 || n != 1 || other != 1 {
		t.Errorf("%s, while sent: %d, %d streams, %d other; want 2xx, 1, 1", name, code, n, other)
	}
	clock.advance(unlistedGrace - time.Second)
	if n, other := nowCount(t, f); n != 1 || other != 1 {
		t.Errorf("%s, between requests: %d streams, %d other; want 1 and 1", name, n, other)
	}
	if code, n, _ := countWhileSending(t, f, "GET", path, tok); code/100 != 2 || n != 1 {
		t.Errorf("%s, asked again: %d, %d streams; want one stream, not two", name, code, n)
	}
	clock.advance(unlistedGrace + time.Second)
	if n, other := nowCount(t, f); n != 0 || other != 0 {
		t.Errorf("%s, %s after the last request: %d streams, %d other; want 0", name, unlistedGrace, n, other)
	}
}

func TestStreamCountHasLiveTV(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	news := withLive(t, f)
	withLiveStream(t, f, news)
	friend := f.userID("friend")
	if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/users/%d/policy", friend), f.adminTok, map[string]any{"allow_transcode": true, "allow_live_tv": true}); r.code != 204 {
		t.Fatalf("grant: %d %s", r.code, r.body)
	}
	if n, other := nowCount(t, f); n != 0 || other != 0 {
		t.Fatalf("before anyone watches: %d streams, %d other", n, other)
	}
	run := startLiveWatch(t, f, f.friendTok, news)
	if n, other := nowCount(t, f); n != 1 || other != 1 {
		t.Errorf("friend watching a live channel: %d streams, %d other; want 1 and 1", n, other)
	}
	if r := f.do("POST", fmt.Sprintf("/api/v1/live/channels/%d/hls/%s/leave", news, run), f.friendTok, nil); r.code != 204 {
		t.Fatalf("leave: %d", r.code)
	}
	if n, _ := nowCount(t, f); n != 0 {
		t.Errorf("after the only viewer left: %d streams", n)
	}
}

func TestStreamCountHasPodcastAudio(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	h := withPodcasts(t, f)
	_, ep := h.subscribe(t, f, f.friendTok, h.explicitURL)
	path := fmt.Sprintf("/api/v1/podcasts/episodes/%d/stream", ep)
	checkUnlisted(t, f, "podcast episode", path, f.friendTok)
	// A seek past the end is answered, but nothing plays.
	if code, n, _ := countWhileSending(t, f, "GET", path, f.friendTok, "Range", "bytes=9000-"); code != 416 || n > 0 {
		t.Errorf("a range past the end: %d, counted %d", code, n)
	}
	if n, _ := nowCount(t, f); n != 0 {
		t.Errorf("after a range past the end: %d streams", n)
	}
}

func TestStreamCountHasLiveMusicArchive(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	withLMA(t, f)
	checkUnlisted(t, f, "Live Music Archive track", "/api/v1/lma/shows/tb1999-04-01.sbd/tracks/2/stream", f.friendTok)
}

// A friend's title is listed on the friend's server, which opened the
// session; on this server only the relay knows it plays. An HLS title is a
// request per segment, so the gap between two must still count.
func TestStreamCountHasAFriendsServer(t *testing.T) {
	t.Parallel()
	p := newPeerPair(t, nil)
	s, r := p.start(p.b.adminTok, map[string]any{"item_id": p.a.movieID, "version_id": p.a.v1080, "capabilities": tclCaps()})
	if r.code != 201 {
		t.Fatalf("start: %d %s", r.code, r.body)
	}
	checkUnlisted(t, p.b, "friend's title", s.Stream.URL, p.b.adminTok)
	// Played again as a new session within the grace period: still one.
	clock := withStreamClock(p.b)
	if code, n, _ := countWhileSending(t, p.b, "GET", s.Stream.URL, p.b.adminTok); code != 200 || n != 1 {
		t.Fatalf("first session: %d, %d streams", code, n)
	}
	// In another version, too.
	again, r := p.start(p.b.adminTok, map[string]any{"item_id": p.a.movieID, "version_id": p.a.v4k, "capabilities": tclCaps()})
	if r.code != 201 || again.SessionID == s.SessionID {
		t.Fatalf("second start: %d %s", r.code, r.body)
	}
	clock.advance(time.Minute)
	if code, n, _ := countWhileSending(t, p.b, "GET", again.Stream.URL, p.b.adminTok); code != 200 || n != 1 {
		t.Errorf("the same title played again as a new session: %d, %d streams; want one", code, n)
	}
}

// Files sent outside a playback session: a download, a trailer, a pre-roll.
func TestStreamCountHasFilesOutsideASession(t *testing.T) {
	t.Parallel()
	f := newExtraFixture(t)
	checkUnlisted(t, f.fixture, "a download", fmt.Sprintf("/api/v1/versions/%d/file", f.v1080), f.adminTok)
	checkUnlisted(t, f.fixture, "a trailer", fmt.Sprintf("/api/v1/extras/%d/file", f.trailer), f.adminTok)
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "Countdown.mp4"), []byte("0123456789"), 0o600); err != nil {
		t.Fatal(err)
	}
	f.srv.Prerolls = preroll.Folder{Dir: dir}
	checkUnlisted(t, f.fixture, "a pre-roll", "/api/v1/preroll?name=Countdown.mp4", f.adminTok)
	// A HEAD sends nothing to play.
	if code, n, _ := countWhileSending(t, f.fixture, "HEAD", fmt.Sprintf("/api/v1/versions/%d/file", f.v1080), f.adminTok); code != 200 || n > 0 {
		t.Errorf("HEAD: %d, counted %d", code, n)
	}
	if n, _ := nowCount(t, f.fixture); n != 0 {
		t.Errorf("after a HEAD: %d streams", n)
	}
}

// The phone's offline copies of tracks and audiobooks are files sent outside
// a listen.
func TestStreamCountHasAudioDownloads(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	m := withMusic(t, f)
	b := withAudiobooks(t, f)
	checkUnlisted(t, f, "a track download", fmt.Sprintf("/api/v1/music/tracks/%d/file", m.flac), f.adminTok)
	checkUnlisted(t, f, "an audiobook download", fmt.Sprintf("/api/v1/audiobooks/files/%d/file", b.m4bFile), f.adminTok)
	checkUnlisted(t, f, "a track converted outside a listen", fmt.Sprintf("/api/v1/music/tracks/%d/stream", m.alac), f.adminTok)
	// A track downloaded, then played converted: one stream, not two.
	if code, n, _ := countWhileSending(t, f, "GET", fmt.Sprintf("/api/v1/music/tracks/%d/file", m.alac), f.adminTok); code != 200 || n != 1 {
		t.Fatalf("download: %d, %d streams", code, n)
	}
	if code, n, _ := countWhileSending(t, f, "GET", fmt.Sprintf("/api/v1/music/tracks/%d/stream", m.alac), f.adminTok); code != 200 || n != 1 {
		t.Errorf("the same track converted after its download: %d, %d streams; want one", code, n)
	}
}
