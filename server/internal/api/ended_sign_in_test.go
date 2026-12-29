package api

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

// inFlight is a request of user's that got past the gate just before their
// sign-in ended. With next, that person signs in then, and the database gives
// them the number of the sign-in that ended. The call runs the handler.
func (f *fixture) inFlight(user, next string) (call func(h http.HandlerFunc, values map[string]string, body any) resp, nextToken string, number int64) {
	f.t.Helper()
	ctx := context.Background()
	_, gone, err := f.srv.Auth.SignInAs(ctx, user, auth.Device{Name: "Tablet"}, "192.168.1.20")
	if err != nil {
		f.t.Fatal(err)
	}
	pol, err := policy.Load(ctx, f.db, gone.User.ID, gone.User.IsAdmin)
	if err != nil {
		f.t.Fatal(err)
	}
	if _, err := f.db.Exec(`DELETE FROM auth_sessions WHERE id = ?`, gone.ID); err != nil {
		f.t.Fatal(err)
	}
	if next != "" {
		tok, sess, err := f.srv.Auth.SignInAs(ctx, next, auth.Device{Name: "Laptop"}, "192.168.1.21")
		if err != nil {
			f.t.Fatal(err)
		}
		if sess.ID != gone.ID {
			f.t.Fatalf("the number was not given out again (%d, then %d), so this proves nothing", gone.ID, sess.ID)
		}
		nextToken = tok
	}
	return func(h http.HandlerFunc, values map[string]string, body any) resp {
		f.t.Helper()
		b, err := json.Marshal(body)
		if err != nil {
			f.t.Fatal(err)
		}
		r := httptest.NewRequest(http.MethodPost, "/", strings.NewReader(string(b)))
		r.Header.Set("Content-Type", "application/json")
		for k, v := range values {
			r.SetPathValue(k, v)
		}
		w := httptest.NewRecorder()
		h(w, r.WithContext(context.WithValue(r.Context(), reqKey, &reqInfo{IP: "192.168.1.20", Session: gone, Policy: pol, Authed: true})))
		return resp{code: w.Code, hdr: w.Header(), body: w.Body.Bytes()}
	}, nextToken, gone.ID
}

// A playback is stored under the sign-in that asked for it, or not at all: one
// that ended a moment before is told to sign in, whoever has its number now.
func TestNoPlaybackStartsUnderASignInThatEnded(t *testing.T) {
	t.Parallel()
	x := newExtraFixture(t)
	f := x.fixture
	m, b := withMusic(t, f), withAudiobooks(t, f)
	grantAll(t, f)
	id := func(k string, v int64) map[string]string { return map[string]string{k: strconv.FormatInt(v, 10)} }
	starts := map[string]struct {
		h      http.HandlerFunc
		values map[string]string
		body   map[string]any
		path   string
	}{
		"a film":         {f.srv.startPlayback, nil, map[string]any{"item_id": f.movieID, "capabilities": tclCaps()}, "/api/v1/playback/sessions"},
		"a film refused": {f.srv.startPlayback, nil, map[string]any{"item_id": f.movieID, "capabilities": map[string]any{}}, ""},
		"an extra":       {f.srv.startPlayback, nil, map[string]any{"extra_id": x.trailer, "capabilities": tclCaps()}, "/api/v1/playback/sessions"},
		"music": {f.srv.musicListen, id("track_id", m.flac), map[string]any{"capabilities": musicBrowserCaps()},
			fmt.Sprintf("/api/v1/music/tracks/%d/sessions", m.flac)},
		"an audiobook": {f.srv.audiobookListen, id("file_id", b.m4bFile), map[string]any{"capabilities": musicBrowserCaps()},
			fmt.Sprintf("/api/v1/audiobooks/files/%d/sessions", b.m4bFile)},
	}
	for name, s := range starts {
		for _, next := range []string{"pete", ""} {
			call, _, number := f.inFlight("friend", next)
			if r := call(s.h, s.values, s.body); r.code != 401 || !strings.Contains(string(r.body), `"error":"unauthorized"`) {
				t.Errorf("%s, number taken by %q: %d %s, want to be told to sign in", name, next, r.code, r.body)
			}
			var owner, under int64
			err := f.db.QueryRow(`SELECT user_id, COALESCE(auth_session_id, 0) FROM playback_sessions ORDER BY rowid DESC LIMIT 1`).Scan(&owner, &under)
			if !errors.Is(err, sql.ErrNoRows) {
				t.Errorf("%s: a playback of user %d was stored under sign-in %d (%d ended; %v)", name, owner, under, number, err)
			}
			if _, err := f.db.Exec(`DELETE FROM playback_sessions`); err != nil {
				t.Fatal(err)
			}
		}
	}
	sum := sha256.Sum256([]byte(f.friendTok))
	// Control: a sign-in that is still there starts each, under its own number.
	for name, s := range starts {
		if s.path == "" {
			continue
		}
		if r := f.do("POST", s.path, f.friendTok, s.body); r.code != 201 {
			t.Errorf("%s: %d %s", name, r.code, r.body)
		}
		var own bool
		if err := f.db.QueryRow(`SELECT a.token_hash = ? FROM playback_sessions p JOIN auth_sessions a ON a.id = p.auth_session_id
			ORDER BY p.rowid DESC LIMIT 1`, sum[:]).Scan(&own); err != nil || !own {
			t.Errorf("%s is not stored under the sign-in that started it: %v", name, err)
		}
	}
}

// A sign-in that ended may still have a request under way on a live channel.
// It takes only its own place, not that of the next sign-in with its number.
func TestALiveViewerIsNotOneWhoseSignInEnded(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	news := withLive(t, f)
	withLiveStream(t, f, news)
	late, laptop, _ := f.inFlight("pete", "pete")
	run := startLiveWatch(t, f, laptop, news)
	// The one that ended was watching this pull as well, and now leaves it.
	at := map[string]string{"channel_id": strconv.FormatInt(news, 10), "run": run}
	if r := late(f.srv.liveWatchPlaylist, at, nil); r.code != 200 {
		t.Fatalf("the playlist: %d %s", r.code, r.body)
	}
	if r := late(f.srv.liveLeave, at, nil); r.code != 204 {
		t.Fatalf("leaving: %d %s", r.code, r.body)
	}
	if n := f.srv.Live.Streams.Running(); n != 1 {
		t.Errorf("%d pulls run, want the one the new sign-in watches", n)
	}
	if r := f.do("GET", fmt.Sprintf("/api/v1/live/channels/%d/hls/%s/index.m3u8", news, run), laptop, nil); r.code != 200 {
		t.Errorf("the new sign-in's channel stopped: %d %s", r.code, r.body)
	}
}
