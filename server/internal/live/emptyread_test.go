package live

import (
	"context"
	"database/sql"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
)

// A provider whose account lapsed, or that is having a bad day, can answer
// 200 with an empty playlist or guide. That is a failed read: Live TV keeps
// the channels and programmes of the last good read, and the source says
// why, rather than empty itself and show a clean refresh.

const goodPlaylist = "#EXTM3U\n#EXTINF:-1 tvg-id=\"n\",News\nhttps://s.example/n.m3u8\n#EXTINF:-1 tvg-id=\"w\",Weather\nhttps://s.example/w.m3u8\n"

const goodGuide = `<tv><channel id="n"><display-name>News</display-name></channel>` +
	`<programme channel="n" start="20000101000000 +0000" stop="29990101000000 +0000"><title>Bulletin</title></programme></tv>`

// providerSource serves a playlist and a guide; playlist and guide replace
// what it answers. It returns the refresher and the source's id.
func providerSource(t *testing.T, playlist, guide *atomic.Value) (*Refresher, int64) {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/list.m3u":
			_, _ = io.WriteString(w, playlist.Load().(string))
		case "/guide.xml":
			_, _ = io.WriteString(w, guide.Load().(string))
		default:
			http.NotFound(w, r)
		}
	}))
	t.Cleanup(srv.Close)
	r := &Refresher{Store: &Store{DB: newDB(t)}, Sources: []SourceSpec{{Name: "T", Location: srv.URL + "/list.m3u", Guide: srv.URL + "/guide.xml"}}, Log: quiet}
	if err := r.Register(context.Background()); err != nil {
		t.Fatal(err)
	}
	return r, r.ids["T"]
}

type sourceState struct {
	channels, programmes, channelCount int
	lastErr, guideErr                  string
}

func stateOf(t *testing.T, r *Refresher, src int64) sourceState {
	t.Helper()
	ctx := context.Background()
	chans, err := r.Store.Channels(ctx, true)
	if err != nil {
		t.Fatal(err)
	}
	var st sourceState
	st.channels = len(chans)
	var lastErr, guideErr sql.NullString
	if err := r.Store.DB.QueryRow(`SELECT (SELECT COUNT(*) FROM programs), last_error, guide_error, channel_count FROM live_sources WHERE id = ?`, src).
		Scan(&st.programmes, &lastErr, &guideErr, &st.channelCount); err != nil {
		t.Fatal(err)
	}
	st.lastErr, st.guideErr = lastErr.String, guideErr.String
	return st
}

func TestEmptyPlaylistIsAFailedRead(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	var playlist, guide atomic.Value
	playlist.Store(goodPlaylist)
	guide.Store(goodGuide)
	r, src := providerSource(t, &playlist, &guide)
	if err := r.ReadNow(ctx, src); err != nil {
		t.Fatal(err)
	}
	if st := stateOf(t, r, src); st.channels != 2 || st.programmes != 1 || st.lastErr != "" || st.guideErr != "" {
		t.Fatalf("good read: %+v", st)
	}

	// Both empty, and a playlist whose only entries are not streams.
	for _, empty := range []string{"#EXTM3U\n", "", "#EXTM3U\n#EXTINF:-1,Menu\nnot-a-stream\n"} {
		playlist.Store(empty)
		guide.Store("<tv></tv>")
		if err := r.ReadNow(ctx, src); err != nil {
			t.Fatal(err)
		}
		st := stateOf(t, r, src)
		if st.channels != 2 || st.channelCount != 2 || st.lastErr == "" {
			t.Errorf("playlist %q: %+v; want the 2 channels kept and last_error saying so", empty, st)
		}
		if st.programmes != 1 {
			t.Errorf("playlist %q, empty guide: %d programmes, want the last good guide kept", empty, st.programmes)
		}
	}

	// The provider recovers: the error clears.
	playlist.Store(goodPlaylist)
	guide.Store(goodGuide)
	if err := r.ReadNow(ctx, src); err != nil {
		t.Fatal(err)
	}
	if st := stateOf(t, r, src); st.channels != 2 || st.lastErr != "" || st.guideErr != "" || st.programmes != 1 {
		t.Errorf("after a good read again: %+v", st)
	}
}

func TestGuideWithNoProgrammesIsAFailedRead(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	var playlist, guide atomic.Value
	playlist.Store(goodPlaylist)
	guide.Store(goodGuide)
	r, src := providerSource(t, &playlist, &guide)
	if err := r.ReadNow(ctx, src); err != nil {
		t.Fatal(err)
	}
	// Empty, a guide whose programmes are all for channels we lack, and a
	// stale one: our channel, but every programme long over.
	for _, empty := range []string{"<tv></tv>",
		`<tv><programme channel="other" start="20000101000000 +0000" stop="29990101000000 +0000"><title>X</title></programme></tv>`,
		`<tv><programme channel="n" start="20000101000000 +0000" stop="20000101010000 +0000"><title>Old</title></programme></tv>`} {
		guide.Store(empty)
		if err := r.ReadNow(ctx, src); err != nil {
			t.Fatal(err)
		}
		st := stateOf(t, r, src)
		if st.programmes != 1 || !strings.Contains(st.guideErr, "no programme for these channels") || st.lastErr != "" || st.channels != 2 {
			t.Errorf("guide %q: %+v; want the last good guide kept, guide_error saying so, the playlist untouched", empty, st)
		}
	}
}
