package artwork

import (
	"context"
	"database/sql"
	"errors"
	"image"
	"image/color"
	"image/png"
	"io"
	"io/fs"
	"log/slog"
	"os"
	"path/filepath"
	"sync/atomic"
	"syscall"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/db"
	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

// share is a movie library with one film: a poster, a 4K file and a 1080p file.
type share struct {
	s                    *Service
	conn                 *sql.DB
	root, poster, hi, lo string
}

var capped = policy.Policy{UserID: 2, LibraryIDs: []int64{1}, MaxResolution: "1080p"}

func newShare(t *testing.T) share {
	t.Helper()
	dir := t.TempDir()
	conn, err := db.Open(filepath.Join(dir, "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = conn.Close() })
	if _, err := db.Migrate(context.Background(), conn, "", slog.New(slog.NewTextHandler(io.Discard, nil))); err != nil {
		t.Fatal(err)
	}
	root := filepath.Join(dir, "Movies")
	sh := share{conn: conn, root: root, poster: filepath.Join(root, "Film", "poster.png"),
		hi: filepath.Join(root, "Film", "film.2160p.mkv"), lo: filepath.Join(root, "Film", "film.1080p.mkv")}
	if err := os.MkdirAll(filepath.Join(root, "Film"), 0o755); err != nil {
		t.Fatal(err)
	}
	writePoster(t, sh.poster, 10)
	for _, v := range []string{sh.hi, sh.lo} {
		if err := os.WriteFile(v, []byte(filepath.Base(v)), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	for _, q := range []string{
		`INSERT INTO libraries (id, name, kind, root_path, created_at, updated_at) VALUES (1, 'Movies', 'movie', '` + root + `', 0, 0)`,
		`INSERT INTO items (id, library_id, kind, group_key, title, sort_title, added_at, updated_at) VALUES (1, 1, 'movie', 'k', 'Film', 'Film', 0, 0)`,
		`INSERT INTO artwork (item_id, kind, source, source_path, updated_at) VALUES (1, 'poster', 'local', '` + sh.poster + `', 0)`,
		`INSERT INTO media_versions (item_id, library_id, path, rel_path, size, mtime, height, resolution, probe_status, added_at, updated_at)
			VALUES (1, 1, '` + sh.hi + `', 'a', 1, 0, 2160, '4K', 'ok', 0, 0)`,
		`INSERT INTO media_versions (item_id, library_id, path, rel_path, size, mtime, height, resolution, probe_status, added_at, updated_at)
			VALUES (1, 1, '` + sh.lo + `', 'b', 1, 0, 1080, '1080p', 'ok', 0, 0)`,
	} {
		if _, err := conn.Exec(q); err != nil {
			t.Fatal(err)
		}
	}
	// A stand-in ffmpeg that writes the name of its input as the "frame".
	ffmpeg := filepath.Join(dir, "ffmpeg")
	body := "#!/bin/sh\nwhile [ $# -gt 1 ]; do [ \"$1\" = -i ] && in=$2; shift; done\nbasename \"$in\" > \"$1\"\n"
	if err := os.WriteFile(ffmpeg, []byte(body), 0o700); err != nil { //nolint:gosec // a test stand-in for ffmpeg
		t.Fatal(err)
	}
	sh.s = New(conn, filepath.Join(dir, "cache"), ffmpeg)
	return sh
}

func writePoster(t *testing.T, path string, shade uint8) {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, 200, 300))
	for y := range 300 {
		for x := range 200 {
			img.Set(x, y, color.RGBA{shade, shade, shade, 255})
		}
	}
	f, err := os.Create(path)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = f.Close() }()
	if err := png.Encode(f, img); err != nil {
		t.Fatal(err)
	}
}

func (sh share) get(t *testing.T, pol policy.Policy, kind string) (string, error) {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	return sh.s.Get(ctx, pol, 1, kind, 200, true)
}

func (sh share) must(t *testing.T, pol policy.Policy, kind string) string {
	t.Helper()
	out, err := sh.get(t, pol, kind)
	if err != nil {
		t.Fatalf("%s: %v", kind, err)
	}
	return out
}

// statting replaces the share's stat for the length of the test.
func statting(t *testing.T, f func(string) (fs.FileInfo, error)) {
	t.Helper()
	statFile = f
	t.Cleanup(func() { statFile = os.Stat })
}

func rename(t *testing.T, from, to string) {
	t.Helper()
	if err := os.Rename(from, to); err != nil {
		t.Fatal(err)
	}
}

func TestSavedPictureSurvivesAnUnreachableShare(t *testing.T) {
	for name, down := range map[string]func(*testing.T, share){
		"root gone": func(t *testing.T, sh share) { rename(t, sh.root, sh.root+".away") },
		// An unmounted share: the mount point is there and empty.
		"root empty": func(t *testing.T, sh share) {
			rename(t, sh.root, sh.root+".away")
			if err := os.Mkdir(sh.root, 0o755); err != nil {
				t.Fatal(err)
			}
		},
		"input/output error": func(t *testing.T, _ share) {
			statting(t, func(p string) (fs.FileInfo, error) { return nil, &fs.PathError{Op: "stat", Path: p, Err: syscall.EIO} })
		},
	} {
		t.Run(name, func(t *testing.T) {
			sh := newShare(t)
			poster, thumb := sh.must(t, all, "poster"), sh.must(t, all, "thumb")
			down(t, sh)
			if got, err := sh.get(t, all, "poster"); got != poster {
				t.Errorf("poster: %q %v, want %s", got, err, poster)
			}
			if got, err := sh.get(t, all, "thumb"); got != thumb {
				t.Errorf("frame: %q %v, want %s", got, err, thumb)
			}
		})
	}
}

func TestAChangedOriginalStillGivesANewPicture(t *testing.T) {
	sh := newShare(t)
	first := sh.must(t, all, "poster")
	writePoster(t, sh.poster, 200)
	later := time.Now().Add(time.Hour)
	if err := os.Chtimes(sh.poster, later, later); err != nil {
		t.Fatal(err)
	}
	second := sh.must(t, all, "poster")
	if second == first {
		t.Fatal("a changed poster served the old copy")
	}
	// The newest copy is the one kept for when the share goes.
	old := time.Now().Add(-time.Hour)
	if err := os.Chtimes(first, old, old); err != nil {
		t.Fatal(err)
	}
	rename(t, sh.root, sh.root+".away")
	if got := sh.must(t, all, "poster"); got != second {
		t.Fatalf("share down: %s, want the last copy %s", got, second)
	}
}

func TestADeletedOriginalHasNoPicture(t *testing.T) {
	sh := newShare(t)
	sh.must(t, all, "poster")
	if err := os.Remove(sh.poster); err != nil {
		t.Fatal(err)
	}
	if got, err := sh.get(t, all, "poster"); !errors.Is(err, ErrNoArtwork) {
		t.Fatalf("deleted poster on a reachable share: %q %v", got, err)
	}
}

// A profile limited to 1080p must not be handed a copy made for another
// profile when the share cannot be read.
func TestAStaleCopyFollowsThePolicy(t *testing.T) {
	sh := newShare(t)
	ov := &policyOverlay{}
	sh.s.Overlays = ov
	poster4K, frame4K := sh.must(t, all, "poster"), sh.must(t, all, "thumb")
	rename(t, sh.root, sh.root+".away")
	for _, kind := range []string{"poster", "thumb"} {
		if got, err := sh.get(t, capped, kind); !errors.Is(err, ErrNoArtwork) {
			t.Errorf("capped %s with only the admin's copy on disk: %q %v", kind, got, err)
		}
	}
	rename(t, sh.root+".away", sh.root)
	poster, frame := sh.must(t, capped, "poster"), sh.must(t, capped, "thumb")
	if poster == poster4K || frame == frame4K {
		t.Fatal("capped and admin share a copy")
	}
	// The admin's copies are now the newer ones.
	now := time.Now().Add(time.Hour)
	for _, p := range []string{poster4K, frame4K} {
		if err := os.Chtimes(p, now, now); err != nil {
			t.Fatal(err)
		}
	}
	rename(t, sh.root, sh.root+".away")
	if got := sh.must(t, capped, "poster"); got != poster {
		t.Errorf("capped poster: %s, want %s", got, poster)
	}
	got := sh.must(t, capped, "thumb")
	body, err := os.ReadFile(got)
	if err != nil || got != frame || string(body) != "film.1080p.mkv\n" {
		t.Errorf("capped frame: %s holds %q (%v), want %s", got, body, err, frame)
	}
}

// policyOverlay badges a poster differently for a capped profile.
type policyOverlay struct{}

func (*policyOverlay) Poster(_ context.Context, _ int64, pol policy.Policy) (string, func(*image.RGBA) error, error) {
	return "badge " + pol.MaxResolution, func(*image.RGBA) error { return nil }, nil
}

func TestAHungStatDoesNotHangASavedPicture(t *testing.T) {
	sh := newShare(t)
	poster := sh.must(t, all, "poster")
	sh.s.copies.Wait = 50 * time.Millisecond
	release := make(chan struct{})
	var stats atomic.Int32
	done := make(chan struct{}, 1)
	statting(t, func(p string) (fs.FileInfo, error) {
		stats.Add(1)
		<-release
		defer func() { done <- struct{}{} }()
		return nil, syscall.EIO
	})
	// Unblock and drain the lookup before statFile is put back.
	t.Cleanup(func() { close(release); <-done })
	for range 3 {
		if got, err := sh.get(t, all, "poster"); got != poster {
			t.Fatalf("hung share: %q %v, want %s", got, err, poster)
		}
	}
	if n := stats.Load(); n != 1 {
		t.Errorf("%d stats of one stalled file, want 1", n)
	}
	// With no copy to show, the request waits, but only as long as its caller.
	ctx, cancel := context.WithTimeout(context.Background(), 200*time.Millisecond)
	defer cancel()
	if _, err := sh.s.Get(ctx, all, 1, "poster", 640, true); !errors.Is(err, context.DeadlineExceeded) {
		t.Errorf("hung share, no copy: %v", err)
	}
}

// A file that answers a stat and then will not read keeps the last copy.
func TestAnUnreadableChangedOriginalKeepsTheLastCopy(t *testing.T) {
	sh := newShare(t)
	poster := sh.must(t, all, "poster")
	if err := os.WriteFile(sh.poster, []byte("half a picture"), 0o600); err != nil {
		t.Fatal(err)
	}
	// The second request meets the failure marker the first one left.
	for range 2 {
		if got, err := sh.get(t, all, "poster"); got != poster {
			t.Fatalf("unreadable original: %q %v, want %s", got, err, poster)
		}
	}
}
