package live

import (
	"context"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// Art fetches programme artwork (the guide's <icon src>) when a viewer first
// asks for it, and keeps it in Dir. Clients never see the link: they ask VCRX
// for a channel's programme by its start time (Store.ProgramArt), and the
// server fetches with Client, which in production is PublicOnlyClient, the
// same rule as channel logos, since a guide's links come from a file the admin
// may not have written. The guide holds thousands of programmes, so artwork is
// fetched on demand rather than at each read like logos, a few at a time, and
// pictures not asked for in a while are deleted.
type Art struct {
	Dir    string
	Client *http.Client

	once   sync.Once
	slots  chan struct{}
	mu     sync.Mutex
	failed map[string]time.Time
	pruned time.Time
}

const (
	// artFetches is how many pictures are fetched at once.
	artFetches = 4
	// artRetry is how long a link that failed is not asked again.
	artRetry = time.Hour
	// artKeep is how long a picture stays after it was fetched.
	artKeep = 3 * 24 * time.Hour
	// maxArtFailures bounds the failed links remembered.
	maxArtFailures = 4096
)

// File is the name in Dir of the picture at loc, fetched now if it is not
// there yet. ErrNotFound when it cannot be had (not an image, too large, not
// public, or failed within the last hour).
func (a *Art) File(ctx context.Context, loc string) (string, error) {
	a.once.Do(func() { a.slots = make(chan struct{}, artFetches) })
	if name, ok := a.cached(loc); ok {
		return name, nil
	}
	a.mu.Lock()
	at, failed := a.failed[loc]
	a.mu.Unlock()
	if failed && time.Since(at) < artRetry {
		return "", ErrNotFound
	}
	select {
	case a.slots <- struct{}{}:
	case <-ctx.Done():
		return "", ctx.Err()
	}
	defer func() { <-a.slots }()
	// Another request may have fetched it while this one waited.
	if name, ok := a.cached(loc); ok {
		return name, nil
	}
	if err := os.MkdirAll(a.Dir, 0o750); err != nil {
		return "", err
	}
	name, err := fetchImage(ctx, a.Client, a.Dir, loc)
	if err != nil {
		if ctx.Err() != nil {
			return "", ctx.Err()
		}
		a.mu.Lock()
		if a.failed == nil || len(a.failed) >= maxArtFailures {
			a.failed = map[string]time.Time{}
		}
		a.failed[loc] = time.Now()
		a.mu.Unlock()
		return "", ErrNotFound
	}
	a.prune()
	return name, nil
}

// cached is the picture at loc if it is in Dir already.
func (a *Art) cached(loc string) (string, bool) {
	base := imageName(loc)
	for _, ext := range logoTypes {
		if fi, err := os.Stat(filepath.Join(a.Dir, base+ext)); err == nil && fi.Mode().IsRegular() {
			return base + ext, true
		}
	}
	return "", false
}

// prune deletes pictures fetched more than artKeep ago, at most once an hour.
func (a *Art) prune() {
	a.mu.Lock()
	if time.Since(a.pruned) < time.Hour {
		a.mu.Unlock()
		return
	}
	a.pruned = time.Now()
	a.mu.Unlock()
	entries, err := os.ReadDir(a.Dir)
	if err != nil {
		return
	}
	for _, e := range entries {
		fi, err := e.Info()
		if err != nil || !fi.Mode().IsRegular() || time.Since(fi.ModTime()) < artKeep {
			continue
		}
		// Only what fetchImage writes: its pictures and its unfinished temp files.
		if imageExt(filepath.Ext(e.Name())) || strings.HasPrefix(e.Name(), ".logo-") {
			_ = os.Remove(filepath.Join(a.Dir, e.Name()))
		}
	}
}

// imageExt reports whether ext is one fetchImage saves pictures with.
func imageExt(ext string) bool {
	for _, e := range logoTypes {
		if e == ext {
			return true
		}
	}
	return false
}
