package api

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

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

// A browser plays a channel as one request that lasts for hours. It ends with
// its sign-in, however that ends, and with no other.
func TestAnOpenLiveStreamEndsWithItsSignIn(t *testing.T) {
	t.Parallel()
	for name, end := range map[string]func(f *fixture, tok string, sum []byte){
		"signed out": func(f *fixture, tok string, _ []byte) {
			if r := f.do("POST", "/api/v1/auth/logout", tok, nil); r.code != 204 {
				t.Errorf("sign out: %d %s", r.code, r.body)
			}
		},
		"expired": func(f *fixture, _ string, sum []byte) {
			if _, err := f.db.Exec(`UPDATE auth_sessions SET expires_at = 1 WHERE token_hash = ?`, sum); err != nil {
				t.Error(err)
			}
		},
	} {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			f := newFixture(t)
			news := withLive(t, f)
			withLiveStream(t, f, news)
			// One account on two devices.
			tablet, laptop := f.login("pete", "adminpass1"), f.login("pete", "adminpass1")
			srv := httptest.NewServer(f.h)
			defer srv.Close()
			defer f.srv.Live.Streams.Close() // ends what is still open
			// play returns once the stream has begun; the channel says when it ends.
			play := func(tok string) (string, chan struct{}) {
				run := startLiveWatch(t, f, tok, news)
				req, _ := http.NewRequestWithContext(t.Context(), http.MethodGet, fmt.Sprintf("%s/api/v1/live/channels/%d/hls/%s/stream.mp4", srv.URL, news, run), nil)
				req.Header.Set("Authorization", "Bearer "+tok)
				r, err := http.DefaultClient.Do(req) //nolint:bodyclose // closed when the reader below ends
				if err != nil || r.StatusCode != 200 {
					t.Fatalf("play: %v %v", r, err)
				}
				ended := make(chan struct{})
				go func() {
					defer close(ended)
					_, _ = io.Copy(io.Discard, r.Body)
					_ = r.Body.Close()
				}()
				return run, ended
			}
			_, tabletEnded := play(tablet)
			run, laptopEnded := play(laptop)
			// The laptop's sign-in is about to run out, last used long ago. Watching is using it.
			mine, theirs := sha256.Sum256([]byte(tablet)), sha256.Sum256([]byte(laptop))
			soon := time.Now().Add(8 * time.Second)
			if _, err := f.db.Exec(`UPDATE auth_sessions SET expires_at = ?, last_seen_at = 1 WHERE token_hash = ?`, soon.UnixMilli(), theirs[:]); err != nil {
				t.Fatal(err)
			}
			select {
			case <-tabletEnded:
				t.Fatal("the stream ended by itself")
			default:
			}
			end(f, tablet, mine[:])
			select {
			case <-tabletEnded:
			case <-time.After(20 * time.Second):
				t.Fatal("the stream still runs 20 seconds after its sign-in ended")
			}
			select {
			case <-laptopEnded:
				t.Error("the other device was interrupted")
			case <-time.After(time.Until(soon) + 4*time.Second): // past its old end and one more check
			}
			var until int64
			if err := f.db.QueryRow(`SELECT expires_at FROM auth_sessions WHERE token_hash = ?`, theirs[:]).Scan(&until); err != nil || until <= soon.UnixMilli() {
				t.Errorf("watching did not keep the sign-in: it ends at %d, was %d (%v)", until, soon.UnixMilli(), err)
			}
			// The one that ended holds no place: the last viewer leaving stops the pull.
			if n := f.srv.Live.Streams.Running(); n != 1 {
				t.Errorf("%d pulls, want the one the other device watches", n)
			}
			if r := f.do("POST", fmt.Sprintf("/api/v1/live/channels/%d/hls/%s/leave", news, run), laptop, nil); r.code != 204 || f.srv.Live.Streams.Running() != 0 {
				t.Errorf("leaving: %d, %d pulls run on with nobody watching", r.code, f.srv.Live.Streams.Running())
			}
		})
	}
}
