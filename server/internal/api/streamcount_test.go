package api

import (
	"fmt"
	"net/http"
	"net/http/httptest"
	"testing"
)

// Activity's stream count is what deploy.sh asks before it restarts the
// server, so every kind of stream must be in it, not only those with a
// playback session row: a live channel, podcast and Live Music Archive audio,
// a friend's server's title, a DLNA file.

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

// probeWriter records Activity's count the first time a stream's body is
// written, which is while the stream is being sent.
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

// countWhileSending plays path as tok on f and returns the response code and
// Activity's counts while the body was being sent.
func countWhileSending(t *testing.T, f *fixture, path, tok string) (code, streams, other int) {
	t.Helper()
	req := httptest.NewRequest("GET", path, nil)
	req.RemoteAddr = "192.168.1.50:40000"
	req.Header.Set("Authorization", "Bearer "+tok)
	w := &probeWriter{ResponseRecorder: httptest.NewRecorder()}
	w.probe = func() { w.streams, w.otherCounts = nowCount(t, f) }
	f.h.ServeHTTP(w, req)
	if !w.probed {
		t.Fatalf("%s sent no body: %d %s", path, w.Code, w.Body.Bytes())
	}
	return w.Code, w.streams, w.otherCounts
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
	code, n, other := countWhileSending(t, f, fmt.Sprintf("/api/v1/podcasts/episodes/%d/stream", ep), f.friendTok)
	if code != 200 || n != 1 || other != 1 {
		t.Errorf("while an episode plays: %d, %d streams, %d other; want 200, 1, 1", code, n, other)
	}
	if n, other := nowCount(t, f); n != 0 || other != 0 {
		t.Errorf("after the episode: %d streams, %d other", n, other)
	}
}

func TestStreamCountHasLiveMusicArchive(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	withLMA(t, f)
	code, n, other := countWhileSending(t, f, "/api/v1/lma/shows/tb1999-04-01.sbd/tracks/2/stream", f.friendTok)
	if code != 200 || n != 1 || other != 1 {
		t.Errorf("while a Live Music Archive track plays: %d, %d streams, %d other; want 200, 1, 1", code, n, other)
	}
	if n, _ := nowCount(t, f); n != 0 {
		t.Errorf("after the track: %d streams", n)
	}
}

// A friend's title is listed on the friend's server, which opened the
// session; on this server only the relay knows it plays.
func TestStreamCountHasAFriendsServer(t *testing.T) {
	t.Parallel()
	p := newPeerPair(t, nil)
	s, r := p.start(p.b.adminTok, map[string]any{"item_id": p.a.movieID, "version_id": p.a.v1080, "capabilities": tclCaps()})
	if r.code != 201 {
		t.Fatalf("start: %d %s", r.code, r.body)
	}
	code, n, other := countWhileSending(t, p.b, s.Stream.URL, p.b.adminTok)
	if code != 200 || n != 1 || other != 1 {
		t.Errorf("while a friend's title plays: %d, %d streams, %d other; want 200, 1, 1", code, n, other)
	}
	if n, _ := nowCount(t, p.b); n != 0 {
		t.Errorf("after it: %d streams", n)
	}
}

var _ http.ResponseWriter = (*probeWriter)(nil)
