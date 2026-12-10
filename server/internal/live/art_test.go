package live

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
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
	a := newArt(filepath.Join(t.TempDir(), "art"), srv.Client())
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
	// The logos' rule: NewArt never fetches from a private or loopback address.
	guarded := NewArt(t.TempDir())
	before := hits.Load()
	if _, err := guarded.File(ctx, srv.URL+"/art.png"); !errors.Is(err, ErrNotFound) || hits.Load() != before {
		t.Errorf("loopback art through NewArt: %v, %d fetches", err, hits.Load()-before)
	}
	// An Art not made by NewArt has no client and fetches nothing.
	if _, err := (&Art{Dir: t.TempDir()}).File(ctx, srv.URL+"/art.png"); !errors.Is(err, errArtOff) || hits.Load() != before {
		t.Errorf("an Art without NewArt: %v", err)
	}
}

// Everyone asking for one link while it is fetched shares that one fetch.
func TestArtSharesOneFetchPerLink(t *testing.T) {
	t.Parallel()
	var hits atomic.Int32
	release := make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		hits.Add(1)
		<-release
		w.Header().Set("Content-Type", "image/jpeg")
		_, _ = w.Write([]byte("jpeg"))
	}))
	t.Cleanup(srv.Close)
	a := newArt(t.TempDir(), srv.Client())
	const callers = 12
	names := make(chan string, callers)
	for range callers {
		go func() {
			name, err := a.File(context.Background(), srv.URL+"/one.jpg")
			if err != nil {
				name = "error: " + err.Error()
			}
			names <- name
		}()
	}
	// Every caller is waiting once the fetch is in and the callers have had time to ask.
	deadline := time.Now().Add(5 * time.Second)
	for hits.Load() == 0 && time.Now().Before(deadline) {
		time.Sleep(5 * time.Millisecond)
	}
	time.Sleep(200 * time.Millisecond)
	close(release)
	first := <-names
	for range callers - 1 {
		if n := <-names; n != first {
			t.Errorf("callers got %q and %q", first, n)
		}
	}
	if n := hits.Load(); n != 1 || strings.HasPrefix(first, "error") {
		t.Errorf("%d upstream requests for %d callers (%s), want one", n, callers, first)
	}
}

// A picture older than artKeep is fetched again rather than served.
func TestArtFetchesAStalePictureAgain(t *testing.T) {
	t.Parallel()
	var hits atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		hits.Add(1)
		w.Header().Set("Content-Type", "image/jpeg")
		_, _ = w.Write([]byte("fresh"))
	}))
	t.Cleanup(srv.Close)
	a := newArt(t.TempDir(), srv.Client())
	loc := srv.URL + "/show.jpg"
	stale := filepath.Join(a.Dir, imageName(loc)+".jpg")
	if err := os.WriteFile(stale, []byte("stale"), 0o600); err != nil {
		t.Fatal(err)
	}
	old := time.Now().Add(-artKeep - time.Minute)
	if err := os.Chtimes(stale, old, old); err != nil {
		t.Fatal(err)
	}
	a.pruned = time.Now() // no sweep: the lookup itself must notice the age
	name, err := a.File(context.Background(), loc)
	body, _ := os.ReadFile(filepath.Join(a.Dir, name))
	if err != nil || hits.Load() != 1 || string(body) != "fresh" {
		t.Errorf("stale picture: %q %v, %d fetches, body %q; want it fetched again", name, err, hits.Load(), body)
	}
}

// The sweep runs on a lookup that writes nothing, at most hourly: old
// pictures go, then the oldest until the folder is under its cap.
func TestArtPrunesOldPicturesAndKeepsUnderTheCap(t *testing.T) {
	t.Parallel()
	dir := t.TempDir()
	write := func(name string, size int, age time.Duration) {
		t.Helper()
		p := filepath.Join(dir, name)
		if err := os.WriteFile(p, make([]byte, size), 0o600); err != nil {
			t.Fatal(err)
		}
		at := time.Now().Add(-age)
		if err := os.Chtimes(p, at, at); err != nil {
			t.Fatal(err)
		}
	}
	write("stale.jpg", 10, artKeep+time.Hour)
	write(".logo-123", 10, artKeep+time.Hour)
	write("notes.txt", 10, artKeep+time.Hour)
	write("oldest.png", 400, 3*time.Hour)
	write("older.png", 400, 2*time.Hour)
	write("newest.png", 400, time.Hour)
	a := newArt(dir, http.DefaultClient)
	a.maxBytes = 900
	// A lookup for a picture that is not there and has failed: no fetch, no write.
	loc := "https://art.example/none.jpg"
	a.failed[loc] = time.Now()
	if _, err := a.File(context.Background(), loc); !errors.Is(err, ErrNotFound) {
		t.Fatalf("failed link: %v", err)
	}
	for n, want := range map[string]bool{"stale.jpg": false, ".logo-123": false, "notes.txt": true,
		"oldest.png": false, "older.png": true, "newest.png": true} {
		if _, err := os.Stat(filepath.Join(dir, n)); (err == nil) != want {
			t.Errorf("%s: present %v, want %v", n, err == nil, want)
		}
	}
	// Within the hour a lookup does not sweep again.
	write("later.jpg", 10, artKeep+time.Hour)
	_, _ = a.File(context.Background(), loc)
	if _, err := os.Stat(filepath.Join(dir, "later.jpg")); err != nil {
		t.Errorf("swept again within the hour: %v", err)
	}
}

// A full failure list forgets its oldest links, not all of them.
func TestArtFailureListDropsTheOldest(t *testing.T) {
	t.Parallel()
	a := newArt(t.TempDir(), http.DefaultClient)
	a.mu.Lock()
	defer a.mu.Unlock()
	for i := range maxArtFailures + 10 {
		a.fail(fmt.Sprintf("https://art.example/%d.jpg", i))
	}
	if len(a.failed) != maxArtFailures {
		t.Fatalf("%d remembered, want %d", len(a.failed), maxArtFailures)
	}
	if a.failedLately("https://art.example/0.jpg") || !a.failedLately("https://art.example/10.jpg") ||
		!a.failedLately(fmt.Sprintf("https://art.example/%d.jpg", maxArtFailures+9)) {
		t.Error("want the ten oldest forgotten and the rest kept")
	}
}
