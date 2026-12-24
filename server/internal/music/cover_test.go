package music

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"
)

func TestSavedCoverSurvivesAnUnreachableShare(t *testing.T) {
	ctx := context.Background()
	dir := t.TempDir()
	root := filepath.Join(dir, "Music")
	cover := filepath.Join(root, "Album", "cover.jpg")
	if err := os.MkdirAll(filepath.Dir(cover), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(cover, []byte("one"), 0o600); err != nil {
		t.Fatal(err)
	}
	// A stand-in ffmpeg that copies its input to the output.
	ffmpeg := filepath.Join(dir, "ffmpeg")
	body := "#!/bin/sh\nwhile [ $# -gt 1 ]; do [ \"$1\" = -i ] && in=${2#file:}; shift; done\ncp \"$in\" \"$1\"\n"
	if err := os.WriteFile(ffmpeg, []byte(body), 0o700); err != nil { //nolint:gosec // a test stand-in for ffmpeg
		t.Fatal(err)
	}
	c := &Covers{FFmpeg: ffmpeg, CacheDir: filepath.Join(dir, "cache")}
	first, err := c.Render(ctx, root, "Album/cover.jpg", 160)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(root, root+".away"); err != nil {
		t.Fatal(err)
	}
	if got, err := c.Render(ctx, root, "Album/cover.jpg", 160); got != first {
		t.Fatalf("share down: %q %v, want %s", got, err, first)
	}
	if _, err := c.Render(ctx, root, "Album/cover.jpg", 320); !errors.Is(err, ErrNotFound) {
		t.Fatalf("share down, width never rendered: %v", err)
	}
	if err := os.Rename(root+".away", root); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(cover, []byte("another"), 0o600); err != nil {
		t.Fatal(err)
	}
	second, err := c.Render(ctx, root, "Album/cover.jpg", 160)
	if err != nil || second == first {
		t.Fatalf("changed cover: %q %v", second, err)
	}
	if err := os.Remove(cover); err != nil {
		t.Fatal(err)
	}
	if got, err := c.Render(ctx, root, "Album/cover.jpg", 160); !errors.Is(err, ErrNotFound) {
		t.Fatalf("deleted cover on a reachable share: %q %v", got, err)
	}
}
