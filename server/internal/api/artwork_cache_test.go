package api

import (
	"fmt"
	"image"
	"image/jpeg"
	"os"
	"path/filepath"
	"testing"
)

// A poster wall shows the same pictures again and again. A browser or app may
// keep one for a day without asking, and asking after that costs a 304 with no
// picture in it. The copy is private: a shared cache must not hand it on.
func TestPosterIsCachedAndRevalidated(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	src := filepath.Join(f.root, "poster.jpg")
	file, err := os.Create(src)
	if err != nil {
		t.Fatal(err)
	}
	if err := jpeg.Encode(file, image.NewRGBA(image.Rect(0, 0, 400, 600)), nil); err != nil {
		t.Fatal(err)
	}
	if err := file.Close(); err != nil {
		t.Fatal(err)
	}
	if _, err := f.db.Exec(`INSERT INTO artwork (item_id, kind, source, source_path, updated_at) VALUES (?, 'poster', 'local', ?, 0)`, f.movieID, src); err != nil {
		t.Fatal(err)
	}
	url := fmt.Sprintf("/api/v1/items/%d/artwork/poster?width=300", f.movieID)
	first := f.do("GET", url, f.friendTok, nil)
	if first.code != 200 || len(first.body) == 0 {
		t.Fatalf("poster: %d, %d bytes", first.code, len(first.body))
	}
	if got := first.hdr.Get("Cache-Control"); got != "private, max-age=86400" {
		t.Errorf("Cache-Control = %q", got)
	}
	since := first.hdr.Get("Last-Modified")
	if since == "" {
		t.Fatal("no Last-Modified, so the picture can never be revalidated")
	}
	again := f.do("GET", url, f.friendTok, nil, "If-Modified-Since", since)
	if again.code != 304 || len(again.body) != 0 {
		t.Errorf("revalidation: %d with %d bytes, want 304 with none", again.code, len(again.body))
	}
	// Permission comes first: a copy someone else holds is no way in.
	if r := f.do("GET", url, f.strangerTok, nil, "If-Modified-Since", since); r.code != 404 {
		t.Errorf("a stranger revalidating: %d, want 404", r.code)
	}
}
