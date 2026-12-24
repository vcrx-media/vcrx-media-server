package live

import (
	"context"
	"database/sql"
	"fmt"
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

// channelList is a playlist of n channels.
func channelList(n int) string {
	var b strings.Builder
	b.WriteString("#EXTM3U\n")
	for i := range n {
		fmt.Fprintf(&b, "#EXTINF:-1 tvg-id=\"c%d\",Channel %d\nhttps://s.example/%d.m3u8\n", i, i, i)
	}
	return b.String()
}

// #202: a scheduled read keeping under a tenth of 20 or more channels is
// refused; the admin's Refresh takes it.
func TestNearEmptyPlaylistIsRefusedOnSchedule(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	var playlist, guide atomic.Value
	playlist.Store(channelList(25))
	guide.Store(goodGuide)
	r, src := providerSource(t, &playlist, &guide)
	if err := r.ReadNow(ctx, src); err != nil {
		t.Fatal(err)
	}
	// One "account expired" channel, and two: both under a tenth of 25.
	for _, n := range []int{1, 2} {
		playlist.Store(channelList(n))
		if err := r.Refresh(ctx, src); err == nil {
			t.Errorf("%d of 25 on schedule: no error", n)
		}
		if st := stateOf(t, r, src); st.channels != 25 || st.channelCount != 25 || !strings.Contains(st.lastErr, fmt.Sprintf("only %d of the 25", n)) {
			t.Errorf("%d of 25 on schedule: %+v; want the 25 kept and last_error saying why", n, st)
		}
	}
	// The admin's Refresh takes it.
	if err := r.ReadNow(ctx, src); err != nil {
		t.Fatal(err)
	}
	if st := stateOf(t, r, src); st.channels != 2 || st.channelCount != 2 || st.lastErr != "" {
		t.Errorf("admin refresh: %+v; want the 2 channels taken and no error", st)
	}
	// Under the floor of 20, a scheduled shrink is taken.
	playlist.Store(channelList(1))
	if err := r.Refresh(ctx, src); err != nil {
		t.Errorf("1 of 2 on schedule: %v", err)
	}
	// A tenth or more is taken on schedule: 25, then 3 (30 >= 25).
	playlist.Store(channelList(25))
	if err := r.ReadNow(ctx, src); err != nil {
		t.Fatal(err)
	}
	playlist.Store(channelList(3))
	if err := r.Refresh(ctx, src); err != nil {
		t.Errorf("3 of 25 on schedule: %v", err)
	}
	if st := stateOf(t, r, src); st.channels != 3 {
		t.Errorf("3 of 25 on schedule: %+v", st)
	}
}

// guideOf is a guide of n programmes for the playlist's "n" channel, each
// a second apart and running to 2999, so every one is in the kept window.
func guideOf(n int) string {
	var b strings.Builder
	b.WriteString(`<tv><channel id="n"><display-name>News</display-name></channel>`)
	for i := range n {
		fmt.Fprintf(&b, `<programme channel="n" start="20000101%02d%02d%02d +0000" stop="29990101000000 +0000"><title>P%d</title></programme>`,
			i/3600, i/60%60, i%60, i)
	}
	b.WriteString(`</tv>`)
	return b.String()
}

// #202: a scheduled guide read keeping under a tenth of 200 or more
// programmes is refused and says why in guide_error; the admin's Refresh
// takes it.
func TestNearEmptyGuideIsRefusedOnSchedule(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	var playlist, guide atomic.Value
	playlist.Store(goodPlaylist)
	guide.Store(guideOf(250))
	r, src := providerSource(t, &playlist, &guide)
	if err := r.ReadNow(ctx, src); err != nil {
		t.Fatal(err)
	}
	if st := stateOf(t, r, src); st.programmes != 250 || st.guideErr != "" {
		t.Fatalf("good read: %+v", st)
	}
	// One matching programme, and 24: both under a tenth of 250.
	for _, n := range []int{1, 24} {
		guide.Store(guideOf(n))
		if err := r.RefreshGuide(ctx, src); err == nil {
			t.Errorf("%d of 250 on schedule: no error", n)
		}
		if st := stateOf(t, r, src); st.programmes != 250 || !strings.Contains(st.guideErr, fmt.Sprintf("only %d of the 250", n)) || st.lastErr != "" {
			t.Errorf("%d of 250 on schedule: %+v; want the 250 kept and guide_error saying why", n, st)
		}
	}
	// The admin's Refresh takes it.
	if err := r.ReadNow(ctx, src); err != nil {
		t.Fatal(err)
	}
	if st := stateOf(t, r, src); st.programmes != 24 || st.guideErr != "" {
		t.Errorf("admin refresh: %+v; want the 24 programmes taken and no error", st)
	}
	// Under the floor of 200, a scheduled shrink is taken.
	guide.Store(guideOf(1))
	if err := r.RefreshGuide(ctx, src); err != nil {
		t.Errorf("1 of 24 on schedule: %v", err)
	}
	// A tenth or more is taken on schedule: 250, then 25 (250 >= 250).
	guide.Store(guideOf(250))
	if err := r.ReadNow(ctx, src); err != nil {
		t.Fatal(err)
	}
	guide.Store(guideOf(25))
	if err := r.RefreshGuide(ctx, src); err != nil {
		t.Errorf("25 of 250 on schedule: %v", err)
	}
	if st := stateOf(t, r, src); st.programmes != 25 || st.guideErr != "" {
		t.Errorf("25 of 250 on schedule: %+v", st)
	}
}

// #202: a playlist past the byte cap says it was cut, not that it was clean.
func TestPlaylistPastTheByteCapIsCut(t *testing.T) {
	t.Parallel()
	body := channelList(10)
	_, truncated, cut, err := parseCapped(strings.NewReader(body), int64(len(body)/2))
	if err != nil || truncated || !cut {
		t.Errorf("half the body: truncated %v, cut %v, err %v; want cut", truncated, cut, err)
	}
	entries, _, cut, err := parseCapped(strings.NewReader(body), int64(len(body)))
	if err != nil || cut || len(entries) != 10 {
		t.Errorf("exactly the cap: %d entries, cut %v, err %v; want all 10, not cut", len(entries), cut, err)
	}
}

// A config source pointed at another playlist starts its count afresh: the
// shrink guard is for one playlist that lost its channels.
func TestANewPlaylistLocationIsNotHeldToTheOldCount(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	s := &Store{DB: newDB(t)}
	r := &Refresher{Store: s}
	const old, moved = "https://a.example/x.m3u", "https://b.example/x.m3u"
	entries := func(n int) []Entry {
		out := make([]Entry, n)
		for i := range out {
			out[i] = Entry{Name: fmt.Sprintf("Channel %d", i), URL: fmt.Sprintf("https://s.example/%d.ts", i)}
		}
		return out
	}
	src, err := s.EnsureSource(ctx, "TV", old, "")
	if err != nil {
		t.Fatal(err)
	}
	if err := s.Sync(ctx, src, entries(100)); err != nil {
		t.Fatal(err)
	}
	for _, c := range []struct {
		loc     string
		refused bool
	}{{old, true}, {moved, false}} {
		if _, err := s.EnsureSource(ctx, "TV", c.loc, ""); err != nil {
			t.Fatal(err)
		}
		if err := r.shrinkCheck(ctx, src, entries(5)); (err != nil) != c.refused {
			t.Errorf("5 of 100 from %s: %v; want refused %v", c.loc, err, c.refused)
		}
	}
}
