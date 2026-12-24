package artwork

import (
	"context"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func exists(path string) bool { _, err := os.Stat(path); return err == nil }

func aged(t *testing.T, path string, age time.Duration) {
	t.Helper()
	at := time.Now().Add(-age)
	if err := os.Chtimes(path, at, at); err != nil {
		t.Fatal(err)
	}
}

func TestANewCopyReplacesTheOldOne(t *testing.T) {
	sh := newShare(t)
	first := sh.must(t, all, "poster")
	aged(t, first, time.Hour)
	other, err := sh.s.Get(context.Background(), all, 1, "poster", 640, true)
	if err != nil {
		t.Fatal(err)
	}
	aged(t, other, time.Hour)
	writePoster(t, sh.poster, 200)
	aged(t, sh.poster, -time.Hour)
	second := sh.must(t, all, "poster")
	if second == first || !exists(second) {
		t.Fatalf("changed poster: %s", second)
	}
	if exists(first) {
		t.Error("the copy of the earlier poster is still there")
	}
	if !exists(other) {
		t.Error("another width's copy, the only one it has, was deleted")
	}
}

func TestPruneKeepsEveryCopyOfATitleStillThere(t *testing.T) {
	sh := newShare(t)
	poster, thumb := sh.must(t, all, "poster"), sh.must(t, all, "thumb")
	item := filepath.Dir(poster)
	gone := filepath.Join(sh.s.CacheDir, "99")
	covers := filepath.Join(sh.s.CacheDir, "music", "x.jpg")
	old := filepath.Join(item, "poster-0123456789abcdef.jpg")
	oldFail := old + ".fail"
	half := filepath.Join(item, ".art-123")
	writing := filepath.Join(item, ".art-456")
	failed := filepath.Join(item, "poster-0123456789abcdef-0123456789abcdef.jpg.fail")
	failing := filepath.Join(item, "poster-0123456789abcdef-fedcba9876543210.jpg.fail")
	for _, p := range []string{filepath.Join(gone, "poster-a.jpg"), covers, old, oldFail, half, writing, failed, failing} {
		if err := os.MkdirAll(filepath.Dir(p), 0o750); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, []byte("x"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	for _, p := range []string{poster, thumb, half, failed, covers} {
		aged(t, p, 30*24*time.Hour)
	}
	// The share is down: these copies are all there is to show.
	rename(t, sh.root, sh.root+".away")
	if err := sh.s.Prune(context.Background()); err != nil {
		t.Fatal(err)
	}
	for _, p := range []string{poster, thumb, covers, writing, failing} {
		if !exists(p) {
			t.Errorf("deleted %s", p)
		}
	}
	for _, p := range []string{gone, old, oldFail, half, failed} {
		if exists(p) {
			t.Errorf("kept %s", p)
		}
	}
}
