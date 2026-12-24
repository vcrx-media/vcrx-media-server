// Package rendercache names the resized copies kept of pictures on a media
// share, so the last copy can still be served while its original cannot be
// read.
//
// A copy is "<prefix>-<version>.jpg". The caller's prefix is everything that
// decides who may see the copy and how it looks (the original's path, the
// width, the badges); the version is the original's size and modification time.
// A copy is only ever found again under the exact prefix it was made with. A
// newer copy under a prefix replaces the older ones; nothing else removes a
// copy of a picture that is still in the library.
package rendercache

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/fsafe"
)

// ErrNone means there is no picture: the original is gone, or cannot be read
// and no copy was ever made.
var ErrNone = errors.New("no original and no copy")

const (
	// defaultWait is how long a lookup waits on the share before it settles
	// for the last copy.
	defaultWait = 2 * time.Second
	// maxStats bounds the lookups in flight under one root. A stalled mount
	// holds a thread per lookup until it answers, and must not use up the
	// lookups of the other roots.
	maxStats = 256
	// hashLen is the length of Hash's result.
	hashLen = 16
)

// Hash is a short, file-name-safe digest of s.
func Hash(s string) string {
	sum := sha256.Sum256([]byte(s))
	return hex.EncodeToString(sum[:hashLen/2])
}

// Stat finds an original: the path to read it by, and its info.
type Stat func() (string, fs.FileInfo, error)

// Found is what Find settled on.
type Found struct {
	// Copy is the copy to serve. It does not exist yet when the original can
	// be read and has not been rendered in its present state.
	Copy string
	// Original is the path to render from; empty when Stale.
	Original string
	// Stale means the original cannot be read now and Copy is the last one made.
	Stale bool
}

// Cache looks originals up without letting a stalled share hold a picture that
// is already on disk. The zero value is ready to use.
type Cache struct {
	// Wait overrides defaultWait.
	Wait time.Duration

	mu    sync.Mutex
	stats map[string]*statCall
	// busy counts the lookups in flight under each root that has any.
	busy map[string]int
}

type statCall struct {
	done    chan struct{}
	started time.Time
	path    string
	info    fs.FileInfo
	err     error
	gone    bool
}

// Find looks up the original at path under root with stat, and names its copy.
// Everyone asking about one original shares one lookup.
func (c *Cache) Find(ctx context.Context, prefix, root, path string, stat Stat) (Found, error) {
	last := func() (Found, error) {
		if p := Last(prefix); p != "" {
			return Found{Copy: p, Stale: true}, nil
		}
		return Found{}, ErrNone
	}
	call := c.lookup(root, path, stat)
	if call == nil {
		return last()
	}
	wait := c.Wait
	if wait == 0 {
		wait = defaultWait
	}
	timer := time.NewTimer(wait - time.Since(call.started))
	defer timer.Stop()
	select {
	case <-call.done:
	case <-ctx.Done():
		return Found{}, ctx.Err()
	case <-timer.C:
		if f, err := last(); err == nil {
			return f, nil
		}
		// Nothing to show instead, so the share is worth waiting for.
		select {
		case <-call.done:
		case <-ctx.Done():
			return Found{}, ctx.Err()
		}
	}
	switch {
	case call.gone:
		return Found{}, ErrNone
	case call.err != nil:
		return last()
	}
	version := Hash(fmt.Sprintf("%d|%d", call.info.Size(), call.info.ModTime().UnixNano()))
	return Found{Copy: prefix + "-" + version + ".jpg", Original: call.path}, nil
}

// lookup joins the lookup in flight for an original or starts one. nil means
// too many are stuck under its root to start another.
func (c *Cache) lookup(root, path string, stat Stat) *statCall {
	key := root + "\x00" + path
	c.mu.Lock()
	defer c.mu.Unlock()
	if call := c.stats[key]; call != nil {
		return call
	}
	if c.busy[root] >= maxStats {
		return nil
	}
	if c.stats == nil {
		c.stats, c.busy = map[string]*statCall{}, map[string]int{}
	}
	call := &statCall{done: make(chan struct{}), started: time.Now()}
	c.stats[key] = call
	c.busy[root]++
	go func() {
		call.path, call.info, call.err = stat()
		call.gone = errors.Is(call.err, fsafe.ErrOutsideRoot) ||
			(errors.Is(call.err, fs.ErrNotExist) && answers(root))
		c.mu.Lock()
		delete(c.stats, key)
		if c.busy[root]--; c.busy[root] == 0 {
			delete(c.busy, root)
		}
		c.mu.Unlock()
		close(call.done)
	}()
	return call
}

// answers reports whether a library root can be listed and holds anything. An
// unmounted share usually leaves an empty folder behind, where every file looks
// deleted.
func answers(root string) bool {
	f, err := os.Open(root) //nolint:gosec // a configured library root
	if err != nil {
		return false
	}
	defer func() { _ = f.Close() }()
	names, _ := f.Readdirnames(1)
	return len(names) > 0
}

// Last is the newest copy made under prefix, or "".
func Last(prefix string) string {
	dir, base := filepath.Split(prefix)
	// Nothing is dropped, so this only lists.
	files, _ := Sweep(dir, func(fs.FileInfo) bool { return false })
	var best string
	var newest time.Time
	for _, fi := range files {
		if isCopy(base, fi.Name()) && (best == "" || fi.ModTime().After(newest)) {
			best, newest = filepath.Join(dir, fi.Name()), fi.ModTime()
		}
	}
	return best
}

// isCopy reports whether name is a finished copy under the prefix base. The
// exact length keeps out a half-written "<copy>.tmp.jpg".
func isCopy(base, name string) bool {
	version, ok := strings.CutPrefix(name, base+"-")
	return ok && len(version) == hashLen+len(".jpg") && strings.HasSuffix(version, ".jpg")
}

// Supersede deletes the copies under prefix older than keep, which was just
// rendered, and their failure markers. Only older ones, so two renders of a
// changing original cannot delete each other's.
func Supersede(prefix, keep string) {
	kept, err := os.Stat(keep)
	if err != nil {
		return
	}
	dir, base := filepath.Split(prefix)
	_, _ = Sweep(dir, func(fi fs.FileInfo) bool {
		return isCopy(base, strings.TrimSuffix(fi.Name(), ".fail")) && fi.ModTime().Before(kept.ModTime())
	})
}

// Sweep deletes the regular files in dir that drop picks and returns the rest.
// A dir that does not exist is empty; one that cannot be read is an error.
func Sweep(dir string, drop func(fs.FileInfo) bool) ([]fs.FileInfo, error) {
	entries, err := os.ReadDir(dir)
	if errors.Is(err, fs.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	var kept []fs.FileInfo
	for _, e := range entries {
		fi, err := e.Info()
		if err != nil || !fi.Mode().IsRegular() {
			continue
		}
		if drop(fi) {
			_ = os.Remove(filepath.Join(dir, fi.Name()))
			continue
		}
		kept = append(kept, fi)
	}
	return kept, nil
}
