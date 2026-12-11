package api

import (
	"fmt"
	"net/http"
	"testing"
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
