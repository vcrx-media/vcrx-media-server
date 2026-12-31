package api

import (
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"testing"

	"github.com/pete-builds/vcrx-media-server/server/internal/remux"
)

// terminatedInTheWindow plays path (a file inside session) as tok, with the
// session terminated by the admin between the handler's check and its
// stream's registration, and returns the status code.
func terminatedInTheWindow(t *testing.T, f *fixture, session, path, tok string) int {
	t.Helper()
	beforeStreamRegister = func(s string) {
		if s != session {
			return
		}
		if r := f.do("POST", "/api/v1/admin/activity/sessions/"+s+"/terminate", f.adminTok, map[string]any{"message": "test"}); r.code != 200 {
			t.Errorf("terminate: %d %s", r.code, r.body)
		}
	}
	defer func() { beforeStreamRegister = nil }()
	return f.do("GET", path, tok, nil, "Range", "bytes=0-99").code
}

// Music and audiobook files and extras close the same window as video: a
// session terminated just before its stream registered answers 410, not the
// file. (Not parallel: beforeStreamRegister is a package variable.)
func TestTerminateInTheWindowCutsEveryFileStream(t *testing.T) {
	f := newFixture(t)
	m := withMusic(t, f)
	b := withAudiobooks(t, f)
	caps := map[string]any{"containers": []string{"flac", "m4a", "m4b", "mp4", "mp3"},
		"audio_codecs": []map[string]any{{"codec": "flac"}, {"codec": "aac"}, {"codec": "alac"}, {"codec": "mp3"}}}
	var s struct {
		SessionID string `json:"session_id"`
		Stream    struct{ URL string }
	}
	listen := func(kind string, id int64) {
		t.Helper()
		r := f.do("POST", fmt.Sprintf("/api/v1/%s/%d/sessions", kind, id), f.adminTok, map[string]any{"capabilities": caps})
		r.json(t, &s)
		if r.code != http.StatusCreated || s.Stream.URL == "" {
			t.Fatalf("listen %s %d: %d %s", kind, id, r.code, r.body)
		}
	}
	listen("music/tracks", m.flac)
	if code := terminatedInTheWindow(t, f, s.SessionID, s.Stream.URL, f.adminTok); code != http.StatusGone {
		t.Errorf("music track terminated in the window: %d, want 410", code)
	}
	listen("audiobooks/files", b.m4bFile)
	if code := terminatedInTheWindow(t, f, s.SessionID, s.Stream.URL, f.adminTok); code != http.StatusGone {
		t.Errorf("audiobook file terminated in the window: %d, want 410", code)
	}
}

// A sign-out in the same window starts no conversion of a song or a book.
func TestSignOutInTheWindowStartsNoConversion(t *testing.T) {
	f := newFixture(t)
	m, b := withMusic(t, f), withAudiobooks(t, f)
	ran := filepath.Join(t.TempDir(), "ran")
	ff := filepath.Join(t.TempDir(), "ffmpeg")
	if err := os.WriteFile(ff, []byte("#!/bin/sh\necho ran > '"+ran+"'\n"), 0o700); err != nil {
		t.Fatal(err)
	}
	f.srv.Remux = remux.New(ff, "ffprobe", 2, nil)
	f.srv.Playback.CanRemux = true
	defer func() { beforeStreamRegister = nil }()
	for _, path := range []string{fmt.Sprintf("/api/v1/music/tracks/%d", m.flac), fmt.Sprintf("/api/v1/audiobooks/files/%d", b.m4bFile)} {
		for _, signOut := range []bool{true, false} {
			tok := f.login("pete", "adminpass1")
			var s struct {
				SessionID string `json:"session_id"`
			}
			beforeStreamRegister = nil
			if r := f.do("POST", path+"/sessions", tok, map[string]any{"capabilities": musicBrowserCaps()}); r.code != http.StatusCreated {
				t.Fatalf("%s: %d %s", path, r.code, r.body)
			} else {
				r.json(t, &s)
			}
			beforeStreamRegister = func(string) {
				if !signOut {
					return
				}
				if r := f.do("POST", "/api/v1/auth/logout", tok, nil); r.code != http.StatusNoContent {
					t.Errorf("sign out: %d %s", r.code, r.body)
				}
			}
			_ = os.Remove(ran)
			code := f.do("GET", path+"/stream?session="+s.SessionID, tok, nil).code
			_, err := os.Stat(ran)
			if signOut && (code != http.StatusGone || err == nil) {
				t.Errorf("%s, signed out in the window: %d, want 410 and no conversion (%v)", path, code, err)
			}
			if !signOut && err != nil {
				t.Errorf("control: %s was not converted: %d %v", path, code, err)
			}
		}
	}
}

func TestTerminateInTheWindowCutsAnExtra(t *testing.T) {
	f := newExtraFixture(t)
	var s struct {
		SessionID string `json:"session_id"`
		Stream    struct{ URL string }
	}
	r := f.do("POST", "/api/v1/playback/sessions", f.adminTok, map[string]any{"extra_id": f.trailer, "capabilities": tclCaps()})
	r.json(t, &s)
	if r.code != http.StatusCreated || s.Stream.URL == "" {
		t.Fatalf("trailer: %d %s", r.code, r.body)
	}
	if code := terminatedInTheWindow(t, f.fixture, s.SessionID, s.Stream.URL, f.adminTok); code != http.StatusGone {
		t.Errorf("trailer terminated in the window: %d, want 410", code)
	}
}
