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

// With maxStats lookups stuck on a stalled share, one more file starts none and
// gets its saved copy, or nothing.
func TestNoMoreLookupsOnceTheLimitIsStuck(t *testing.T) {
	dir := t.TempDir()
	c := &Cache{Wait: time.Millisecond}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	release := make(chan struct{})
	var stuck sync.WaitGroup
	stuck.Add(maxStats)
	// Let every lookup go before the test ends.
	defer func() { close(release); stuck.Wait() }()
	for i := range maxStats {
		_, _ = c.Find(ctx, filepath.Join(dir, "none"), dir, strconv.Itoa(i), func() (string, fs.FileInfo, error) {
			defer stuck.Done()
			<-release
			return "", nil, fs.ErrPermission
		})
	}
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
}
