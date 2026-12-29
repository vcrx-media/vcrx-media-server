package api

import (
	"context"
	"crypto/sha256"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	osexec "os/exec"
	"sync"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/remux"
)

// heldPlayer has asked for a file and reads nothing of it until it is let go,
// so its answer is still being sent for as long as a test needs.
type heldPlayer struct {
	*httptest.ResponseRecorder
	began, cut, free, done chan struct{}
	begin, end             sync.Once
}

func (p *heldPlayer) Write(b []byte) (int, error) {
	p.begin.Do(func() { close(p.began) })
	select {
	case <-p.cut:
		return 0, os.ErrDeadlineExceeded
	case <-p.free:
		return p.ResponseRecorder.Write(b)
	}
}

// SetWriteDeadline is how the server ends a write that waits.
func (p *heldPlayer) SetWriteDeadline(time.Time) error {
	p.end.Do(func() { close(p.cut) })
	return nil
}

// hold plays path as tok and returns once the first bytes are on their way.
func (f *fixture) hold(path, tok string) *heldPlayer {
	f.t.Helper()
	p := &heldPlayer{ResponseRecorder: httptest.NewRecorder(), began: make(chan struct{}), cut: make(chan struct{}),
		free: make(chan struct{}), done: make(chan struct{})}
	r := httptest.NewRequest(http.MethodGet, path, nil)
	r.Header.Set("Authorization", "Bearer "+tok)
	go func() {
		defer close(p.done)
		f.h.ServeHTTP(p, r)
	}()
	select {
	case <-p.began:
	case <-p.done:
		f.t.Fatalf("%s: nothing was sent: %d", path, p.Code)
	case <-time.After(20 * time.Second):
		f.t.Fatalf("%s did not begin", path)
	}
	return p
}

// wasCut says whether the server ended the answer.
func (p *heldPlayer) wasCut() bool {
	select {
	case <-p.done:
		return true
	case <-time.After(5 * time.Second):
		return false
	}
}

// playsOn fails if the answer was ended, and lets it run to its end.
func (p *heldPlayer) playsOn(t *testing.T, what string) {
	t.Helper()
	select {
	case <-p.cut:
		t.Errorf("%s was cut", what)
	case <-time.After(200 * time.Millisecond):
	}
	close(p.free)
	<-p.done
	if p.Code != 200 || p.Body.Len() == 0 {
		t.Errorf("%s: %d, %d bytes", what, p.Code, p.Body.Len())
	}
}

// Whoever ends a sign-in on purpose ends what plays under it: that device's
// and no other's. A sign-in that only ran out lets its film or song finish.
func TestEndingASignInCutsWhatItPlays(t *testing.T) {
	t.Parallel()
	ff, err1 := osexec.LookPath("ffmpeg")
	fp, err2 := osexec.LookPath("ffprobe")
	if err1 != nil || err2 != nil {
		if os.Getenv("CI") != "" {
			t.Fatal("ffmpeg must be installed in CI")
		}
		t.Skip("ffmpeg or ffprobe not on PATH")
	}
	x := newExtraFixture(t)
	f := x.fixture
	f.srv.Playback.CanRemux = true
	f.srv.Remux = remux.New(ff, fp, 4, nil)
	m, b := withMusic(t, f), withAudiobooks(t, f)
	// The episode becomes a real film with sound a browser cannot play.
	var path string
	if err := f.db.QueryRow(`SELECT path FROM media_versions WHERE id = ?`, f.episodeVerID).Scan(&path); err != nil {
		t.Fatal(err)
	}
	if msg, err := osexec.Command(ff, "-nostdin", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=24:duration=10",
		"-f", "lavfi", "-i", "sine=duration=10", "-c:v", "libx264", "-g", "48", "-pix_fmt", "yuv420p", "-c:a", "ac3", "-f", "matroska", "-y", path).CombinedOutput(); err != nil {
		t.Fatalf("make the film: %v %s", err, msg)
	}
	for _, q := range []string{`UPDATE media_versions SET video_codec = 'h264', video_profile = 'high', bit_depth = 8 WHERE id = ?`,
		`INSERT INTO media_streams (version_id, stream_index, kind, codec, channels, is_default) VALUES (?, 1, 'audio', 'ac3', 2, 1)`} {
		if _, err := f.db.Exec(q, f.episodeVerID); err != nil {
			t.Fatal(err)
		}
	}

	films := "/api/v1/playback/sessions"
	track, file := fmt.Sprintf("/api/v1/music/tracks/%d", m.flac), fmt.Sprintf("/api/v1/audiobooks/files/%d", b.m4bFile)
	listen := map[string]any{"capabilities": musicBrowserCaps()}
	for name, k := range map[string]struct {
		start string
		body  map[string]any
		play  string // with the session's id
	}{
		"a film": {films, map[string]any{"item_id": f.movieID, "version_id": f.v1080, "capabilities": tclCaps()},
			fmt.Sprintf("/api/v1/versions/%d/file?session=%%s", f.v1080)},
		"a converted film": {films, map[string]any{"item_id": f.episodeID, "capabilities": browserCaps(true)}, films + "/%s/stream.mp4"},
		"an extra": {films, map[string]any{"extra_id": x.trailer, "capabilities": tclCaps()},
			fmt.Sprintf("/api/v1/extras/%d/file?session=%%s", x.trailer)},
		"music":                 {track + "/sessions", listen, track + "/file?session=%s"},
		"converted music":       {track + "/sessions", listen, track + "/stream?session=%s"},
		"an audiobook":          {file + "/sessions", listen, file + "/file?session=%s"},
		"a converted audiobook": {file + "/sessions", listen, file + "/stream?session=%s"},
	} {
		play := func(tok string) *heldPlayer {
			t.Helper()
			var s struct {
				SessionID string `json:"session_id"`
			}
			r := f.do("POST", k.start, tok, k.body)
			if r.code != 201 {
				t.Fatalf("%s: %d %s", name, r.code, r.body)
			}
			r.json(t, &s)
			return f.hold(fmt.Sprintf(k.play, s.SessionID), tok)
		}
		// One account on three devices.
		tablet, laptop, old := f.login("pete", "adminpass1"), f.login("pete", "adminpass1"), f.login("pete", "adminpass1")
		onTablet, onLaptop, onOld := play(tablet), play(laptop), play(old)
		if r := f.do("POST", "/api/v1/auth/logout", tablet, nil); r.code != 204 {
			t.Fatalf("sign out: %d %s", r.code, r.body)
		}
		if !onTablet.wasCut() {
			t.Errorf("%s plays on after its device was signed out", name)
			close(onTablet.free)
		}
		sum := sha256.Sum256([]byte(old))
		if _, err := f.db.Exec(`UPDATE auth_sessions SET expires_at = 1 WHERE token_hash = ?`, sum[:]); err != nil {
			t.Fatal(err)
		}
		if n, err := f.srv.Auth.PurgeExpired(context.Background()); err != nil || n != 1 {
			t.Fatalf("%d sign-ins ran out: %v", n, err)
		}
		f.srv.CutExpiredDevices(context.Background()) // what runs every minute
		wantError(t, name+", the next request", f.do("GET", "/api/v1/me", old, nil), 401, "unauthorized")
		onOld.playsOn(t, name+" of a sign-in that ran out")
		onLaptop.playsOn(t, name+" of the other device")
	}

	// The password is changed by another process, `vcrx user passwd`.
	friend := holdFilm(t, f, f.friendTok)
	mine := holdFilm(t, f, f.login("pete", "adminpass1"))
	cli := &auth.Store{DB: f.db, TTL: time.Hour}
	if err := cli.SetPassword(context.Background(), f.userID("friend"), "friendpass2"); err != nil {
		t.Fatal(err)
	}
	f.srv.CutExpiredDevices(context.Background())
	if !friend.wasCut() {
		t.Error("a film plays on after the password change that signed its device out")
		close(friend.free)
	}
	mine.playsOn(t, "another account's film")
}

// holdFilm holds the 1080p film as tok.
func holdFilm(t *testing.T, f *fixture, tok string) *heldPlayer {
	t.Helper()
	c := &castFixture{fixture: f}
	return f.hold(fmt.Sprintf("/api/v1/versions/%d/file?session=%s", f.v1080, c.open(tok, f.movieID, f.v1080)), tok)
}

// A device that changes profile has left the old one, and what played there.
func TestAProfileSwitchCutsWhatTheOldProfilePlays(t *testing.T) {
	t.Parallel()
	f := newHouseholdFixture(t)
	tv, phone := f.login("pete", "adminpass1"), f.login("pete", "adminpass1")
	onTV, onPhone := holdFilm(t, f.fixture, tv), holdFilm(t, f.fixture, phone)
	if r := f.switchTo(tv, f.robin, nil); r.code != 200 {
		t.Fatalf("switch: %d %s", r.code, r.body)
	}
	if !onTV.wasCut() {
		t.Error("the old profile's film plays on after the switch")
		close(onTV.free)
	}
	onPhone.playsOn(t, "the film on a device that did not switch")
}

// A sign-out under way as its sign-in ends leaves alone the next sign-in,
// which has its number, and what that one plays.
func TestALateSignOutCutsNobodyElse(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	late, laptop, _ := f.inFlight("friend", "pete")
	film := holdFilm(t, f, laptop)
	if r := late(f.srv.logout, nil, nil); r.code != 204 {
		t.Errorf("sign out: %d %s", r.code, r.body)
	}
	film.playsOn(t, "the next sign-in's film")
	if r := f.do("GET", "/api/v1/me", laptop, nil); r.code != 200 {
		t.Errorf("the next sign-in: %d", r.code)
	}
}
