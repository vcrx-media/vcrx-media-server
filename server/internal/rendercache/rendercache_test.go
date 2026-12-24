package rendercache

import (
	"context"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"strconv"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestLastSkipsWhatIsNotAFinishedCopy(t *testing.T) {
	dir := t.TempDir()
	prefix := filepath.Join(dir, "poster-"+Hash("a"))
	for _, name := range []string{
		"poster-" + Hash("a") + "-" + Hash("v") + ".jpg.tmp.jpg",
		"poster-" + Hash("a") + "-" + Hash("v") + ".jpg.fail",
		"poster-" + Hash("b") + "-" + Hash("v") + ".jpg",
	} {
		if err := os.WriteFile(filepath.Join(dir, name), nil, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	if got := Last(prefix); got != "" {
		t.Fatalf("Last = %s, want none", got)
	}
}

func TestTheNewestCopyIsServedAndOnlyOlderOnesGo(t *testing.T) {
	dir := t.TempDir()
	prefix := filepath.Join(dir, "poster-"+Hash("a"))
	var copies []string
	for i, v := range []string{"one", "two", "three"} {
		p := prefix + "-" + Hash(v) + ".jpg"
		if err := os.WriteFile(p, nil, 0o600); err != nil {
			t.Fatal(err)
		}
		at := time.Now().Add(time.Duration(i-3) * time.Hour)
		if err := os.Chtimes(p, at, at); err != nil {
			t.Fatal(err)
		}
		copies = append(copies, p)
	}
	if got := Last(prefix); got != copies[2] {
		t.Fatalf("Last = %s, want the newest %s", got, copies[2])
	}
	// Superseding by the middle one leaves what was rendered after it.
	Supersede(prefix, copies[1])
	for i, want := range []bool{false, true, true} {
		if _, err := os.Stat(copies[i]); (err == nil) != want {
			t.Errorf("copy %d: kept %v, want %v", i, err == nil, want)
		}
	}
}

// stall starts maxStats lookups under root that do not answer until the
// returned func is called, which waits for them all to finish.
func stall(t *testing.T, c *Cache, root string) (answer func()) {
	t.Helper()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	release := make(chan struct{})
	var calls []*statCall
	for i := range maxStats {
		path := strconv.Itoa(i)
		_, _ = c.Find(ctx, filepath.Join(root, "none"), root, path, func() (string, fs.FileInfo, error) {
			<-release
			return "", nil, fs.ErrPermission
		})
		c.mu.Lock()
		calls = append(calls, c.stats[root+"\x00"+path])
		c.mu.Unlock()
	}
	return sync.OnceFunc(func() {
		close(release)
		for _, call := range calls {
			<-call.done
		}
	})
}

// With maxStats lookups stuck under a root, one more file there starts none and
// gets its saved copy, or nothing. Another root is not affected.
func TestNoMoreLookupsUnderARootOnceItsLimitIsStuck(t *testing.T) {
	dir, healthy := t.TempDir(), t.TempDir()
	c := &Cache{Wait: time.Millisecond}
	answer := stall(t, c, dir)
	defer answer()
	var more atomic.Int32
	stat := func() (string, fs.FileInfo, error) {
		more.Add(1)
		return "", nil, fs.ErrPermission
	}
	saved := filepath.Join(dir, "saved-"+Hash("v")+".jpg")
	if err := os.WriteFile(saved, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	got, err := c.Find(context.Background(), filepath.Join(dir, "saved"), dir, "with a copy", stat)
	if err != nil || got != (Found{Copy: saved, Stale: true}) {
		t.Errorf("with a copy: %+v %v", got, err)
	}
	if _, err := c.Find(context.Background(), filepath.Join(dir, "none"), dir, "without", stat); !errors.Is(err, ErrNone) {
		t.Errorf("without a copy: %v, want ErrNone", err)
	}
	if n := more.Load(); n != 0 {
		t.Errorf("%d lookups started past the limit", n)
	}

	original := filepath.Join(healthy, "poster.jpg")
	if err := os.WriteFile(original, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	got, err = c.Find(context.Background(), filepath.Join(healthy, "none"), healthy, original, func() (string, fs.FileInfo, error) {
		fi, err := os.Stat(original)
		return original, fi, err
	})
	if err != nil || got.Original != original || got.Stale {
		t.Errorf("another root, no copy: %+v %v", got, err)
	}

	// Once the stuck ones answer, the root is looked at again and nothing is
	// counted against it.
	answer()
	if _, err := c.Find(context.Background(), filepath.Join(dir, "none"), dir, "later", stat); !errors.Is(err, ErrNone) || more.Load() != 1 {
		t.Errorf("after the share answered: %v, %d lookups, want 1", err, more.Load())
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if len(c.busy) != 0 || len(c.stats) != 0 {
		t.Errorf("left behind: %d roots, %d lookups", len(c.busy), len(c.stats))
	}
}
