package live

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// The guide keeps a programme's artwork link, says has_art, and hands the
// link only to ProgramArt: never to a client.
func TestGuideKeepsProgrammeArtOnTheServer(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	s := &Store{DB: newDB(t), Now: func() time.Time { return guideAt }}
	h := time.Hour
	start := guideAt.Add(-h / 2)
	guide := writeGuide(t, `<tv>`+
		`<programme start="`+xmltvTime(start)+`" stop="`+xmltvTime(guideAt.Add(h/2))+`" channel="news"><title>Evening News</title>`+
		`<icon src="https://art.example/secret-token/evening.jpg"/></programme>`+
		programme("news", "Late News", guideAt.Add(h/2), guideAt.Add(3*h/2))+
		`</tv>`)
	r := &Refresher{Store: s, Log: quiet, Sources: []SourceSpec{{Name: "Free", Location: "/config/free.m3u", Guide: guide}}}
	if err := r.Register(ctx); err != nil {
		t.Fatal(err)
	}
	src := r.ids["Free"]
	if err := s.Sync(ctx, src, []Entry{{Name: "News", TvgID: "news", Number: "1", URL: "https://s.example/n.m3u8"}}); err != nil {
		t.Fatal(err)
	}
	if err := r.RefreshGuide(ctx, src); err != nil {
		t.Fatal(err)
	}
	chans, _ := s.Channels(ctx, true)
	if err := s.NowNext(ctx, chans); err != nil {
		t.Fatal(err)
	}
	if chans[0].Now == nil || !chans[0].Now.HasArt || chans[0].Next == nil || chans[0].Next.HasArt {
		t.Fatalf("now %+v next %+v: want art on now only", chans[0].Now, chans[0].Next)
	}
	g, _ := s.Guide(ctx, true, guideAt, guideAt.Add(h))
	out, _ := json.Marshal(map[string]any{"channels": chans, "guide": g})
	if strings.Contains(string(out), "art.example") || !strings.Contains(string(out), `"has_art":true`) {
		t.Errorf("the client's view: %s", out)
	}
	id := chans[0].ID
	if loc, err := s.ProgramArt(ctx, id, start.UnixMilli(), true); err != nil || loc != "https://art.example/secret-token/evening.jpg" {
		t.Errorf("ProgramArt: %q %v", loc, err)
	}
	for name, call := range map[string]func() error{
		"no grant":   func() error { _, err := s.ProgramArt(ctx, id, start.UnixMilli(), false); return err },
		"no artwork": func() error { _, err := s.ProgramArt(ctx, id, guideAt.Add(h/2).UnixMilli(), true); return err },
		"no such":    func() error { _, err := s.ProgramArt(ctx, id, 1, true); return err },
	} {
		if err := call(); !errors.Is(err, ErrNotFound) {
			t.Errorf("%s: %v, want ErrNotFound", name, err)
		}
	}
	off := false
	if err := s.Update(ctx, id, ChannelUpdate{Enabled: &off}); err != nil {
		t.Fatal(err)
	}
	if _, err := s.ProgramArt(ctx, id, start.UnixMilli(), true); !errors.Is(err, ErrNotFound) {
		t.Errorf("a disabled channel's art: %v, want ErrNotFound", err)
	}
}

func TestArtIsFetchedOnceAndFailuresAreNotRetriedAtOnce(t *testing.T) {
	t.Parallel()
	var hits atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		switch r.URL.Path {
		case "/art.png":
			w.Header().Set("Content-Type", "image/png")
			_, _ = w.Write([]byte("\x89PNG\r\n\x1a\nart"))
		case "/page":
			w.Header().Set("Content-Type", "text/html")
			_, _ = w.Write([]byte("<html>"))
		default:
			http.NotFound(w, r)
		}
	}))
	t.Cleanup(srv.Close)
	ctx := context.Background()
	a := &Art{Dir: filepath.Join(t.TempDir(), "art"), Client: srv.Client()}
	name, err := a.File(ctx, srv.URL+"/art.png")
	if err != nil || !strings.HasSuffix(name, ".png") {
		t.Fatalf("first fetch: %q %v", name, err)
	}
	if again, err := a.File(ctx, srv.URL+"/art.png"); err != nil || again != name || hits.Load() != 1 {
		t.Errorf("second ask: %q %v after %d fetches, want the kept file and one fetch", again, err, hits.Load())
	}
	for _, path := range []string{"/missing", "/page"} {
		if _, err := a.File(ctx, srv.URL+path); !errors.Is(err, ErrNotFound) {
			t.Errorf("%s: %v, want ErrNotFound", path, err)
		}
		before := hits.Load()
		if _, err := a.File(ctx, srv.URL+path); !errors.Is(err, ErrNotFound) || hits.Load() != before {
			t.Errorf("%s asked again: %v, %d new fetches, want none within the hour", path, err, hits.Load()-before)
		}
	}
	// The logos' rule: a link to a private or loopback address is never fetched.
	guarded := &Art{Dir: t.TempDir(), Client: PublicOnlyClient(2 * time.Second)}
	before := hits.Load()
	if _, err := guarded.File(ctx, srv.URL+"/art.png"); !errors.Is(err, ErrNotFound) || hits.Load() != before {
		t.Errorf("loopback art through the public-only client: %v, %d fetches", err, hits.Load()-before)
	}
}

func TestArtPrunesPicturesNotFetchedLately(t *testing.T) {
	t.Parallel()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "image/jpeg")
		_, _ = w.Write([]byte("jpeg"))
	}))
	t.Cleanup(srv.Close)
	dir := t.TempDir()
	old := time.Now().Add(-artKeep - time.Hour)
	for _, n := range []string{"stale.jpg", ".logo-123", "notes.txt"} {
		p := filepath.Join(dir, n)
		if err := os.WriteFile(p, []byte("x"), 0o600); err != nil {
			t.Fatal(err)
		}
		if err := os.Chtimes(p, old, old); err != nil {
			t.Fatal(err)
		}
	}
	a := &Art{Dir: dir, Client: srv.Client()}
	fresh, err := a.File(context.Background(), srv.URL+"/new.jpg")
	if err != nil {
		t.Fatal(err)
	}
	for n, want := range map[string]bool{"stale.jpg": false, ".logo-123": false, "notes.txt": true, fresh: true} {
		if _, err := os.Stat(filepath.Join(dir, n)); (err == nil) != want {
			t.Errorf("%s: present %v, want %v", n, err == nil, want)
		}
	}
}
