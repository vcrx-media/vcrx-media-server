package live

import (
	"context"
	"errors"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

// Art fetches programme artwork (the guide's <icon src>) when a viewer first
// asks for it, and keeps it in a folder. Clients never see the link: they ask
// VCRX for a channel's programme by its start time (Store.ProgramArt), and the
// server fetches with PublicOnlyClient, the same rule as channel logos, since
// a guide's links come from a file the admin may not have written. The guide
// holds thousands of programmes, so artwork is fetched on demand rather than
// at each read like logos: one fetch per link however many ask at once, a few
// links at a time, and pictures older than a few days, or past the folder's
// size cap, are deleted.
type Art struct {
	Dir string
	// client is PublicOnlyClient (NewArt). An Art made any other way has none
	// and fetches nothing.
	client *http.Client
	// maxBytes caps the folder; the oldest pictures go first.
	maxBytes int64

	slots    chan struct{}
	mu       sync.Mutex
	inflight map[string]*artCall
	failed   map[string]time.Time
	// failedOrder is failed's links oldest first, so a full list drops its
	// oldest rather than forgetting every failure at once.
	failedOrder []artFailure
	pruned      time.Time
}

type artCall struct {
	done chan struct{}
	name string
	err  error
}

type artFailure struct {
	loc string
	at  time.Time
}

const (
	// artFetches is how many pictures are fetched at once.
	artFetches = 4
	// artTimeout bounds each step of a fetch (PublicOnlyClient gives the whole
	// request twice this), shorter than logos' so a few hosts that hang cannot
	// hold every slot for long.
	artTimeout = 3 * time.Second
	// artRetry is how long a link that failed is not asked again.
	artRetry = time.Hour
	// artKeep is how long a picture is used before it is fetched again.
	artKeep = 3 * 24 * time.Hour
	// artPruneEvery is how often the folder is swept on a lookup.
	artPruneEvery = time.Hour
	// maxArtFailures bounds the failed links remembered.
	maxArtFailures = 4096
	// DefaultArtBytes caps the artwork folder.
	DefaultArtBytes = 256 << 20
)

// errArtOff is an Art not made by NewArt: it has no client it may fetch with.
var errArtOff = errors.New("programme artwork has no fetcher: use NewArt")

// NewArt keeps programme artwork in dir, fetched from public addresses only.
func NewArt(dir string) *Art {
	return newArt(dir, PublicOnlyClient(artTimeout))
}

// newArt is NewArt with another client, for tests on loopback.
func newArt(dir string, client *http.Client) *Art {
	return &Art{Dir: dir, client: client, maxBytes: DefaultArtBytes, slots: make(chan struct{}, artFetches),
		inflight: map[string]*artCall{}, failed: map[string]time.Time{}}
}

// File is the name in Dir of the picture at loc, fetched now if it is not
// there or is older than artKeep. Everyone asking for one link while it is
// fetched waits on that one fetch. ErrNotFound when it cannot be had (not an
// image, too large, not public, or failed within the last hour).
func (a *Art) File(ctx context.Context, loc string) (string, error) {
	if a.client == nil {
		return "", errArtOff
	}
	a.prune(false)
	if name, ok := a.cached(loc); ok {
		return name, nil
	}
	a.mu.Lock()
	if a.failedLately(loc) {
		a.mu.Unlock()
		return "", ErrNotFound
	}
	call := a.inflight[loc]
	if call == nil {
		call = &artCall{done: make(chan struct{})}
		a.inflight[loc] = call
		// The fetch is the link's, not this request's: it finishes for the
		// others waiting even if this caller goes away.
		go a.fetch(loc, call)
	}
	a.mu.Unlock()
	select {
	case <-call.done:
		return call.name, call.err
	case <-ctx.Done():
		return "", ctx.Err()
	}
}

// fetch runs one link's fetch in a slot and hands the result to its callers.
func (a *Art) fetch(loc string, call *artCall) {
	call.name, call.err = a.fetchInSlot(loc)
	a.mu.Lock()
	delete(a.inflight, loc)
	if errors.Is(call.err, ErrNotFound) {
		a.fail(loc)
	}
	a.mu.Unlock()
	close(call.done)
}

func (a *Art) fetchInSlot(loc string) (string, error) {
	a.slots <- struct{}{}
	defer func() { <-a.slots }()
	// While this waited for a slot, the link may have failed for another
	// fetch or been fetched by one.
	a.mu.Lock()
	failed := a.failedLately(loc)
	a.mu.Unlock()
	if failed {
		return "", ErrNotFound
	}
	if name, ok := a.cached(loc); ok {
		return name, nil
	}
	if err := os.MkdirAll(a.Dir, 0o750); err != nil {
		return "", err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*artTimeout)
	defer cancel()
	name, err := fetchImage(ctx, a.client, a.Dir, loc)
	if err != nil {
		return "", ErrNotFound
	}
	a.prune(true)
	return name, nil
}

// failedLately reports a link that failed within artRetry. a.mu is held.
func (a *Art) failedLately(loc string) bool {
	at, ok := a.failed[loc]
	return ok && time.Since(at) < artRetry
}

// fail remembers a failed link, dropping the oldest when the list is full. a.mu is held.
func (a *Art) fail(loc string) {
	now := time.Now()
	a.failed[loc] = now
	a.failedOrder = append(a.failedOrder, artFailure{loc, now})
	for len(a.failed) > maxArtFailures && len(a.failedOrder) > 0 {
		f := a.failedOrder[0]
		a.failedOrder = a.failedOrder[1:]
		// A link that failed again since has a newer entry; keep it.
		if a.failed[f.loc].Equal(f.at) {
			delete(a.failed, f.loc)
		}
	}
	// Stale entries for links that failed again pile up in failedOrder; drop them.
	if len(a.failedOrder) > 2*maxArtFailures {
		kept := a.failedOrder[:0]
		for _, f := range a.failedOrder {
			if a.failed[f.loc].Equal(f.at) {
				kept = append(kept, f)
			}
		}
		a.failedOrder = kept
	}
}

// cached is the picture at loc if it is in Dir and younger than artKeep.
func (a *Art) cached(loc string) (string, bool) {
	base := imageName(loc)
	for _, ext := range logoTypes {
		fi, err := os.Stat(filepath.Join(a.Dir, base+ext))
		if err == nil && fi.Mode().IsRegular() && time.Since(fi.ModTime()) < artKeep {
			return base + ext, true
		}
	}
	return "", false
}

// prune deletes pictures older than artKeep, then the oldest until the folder
// is under maxBytes: on any lookup at most once an hour, and after every
// picture written (now), so the cap holds between sweeps.
func (a *Art) prune(now bool) {
	a.mu.Lock()
	if !now && time.Since(a.pruned) < artPruneEvery {
		a.mu.Unlock()
		return
	}
	a.pruned = time.Now()
	a.mu.Unlock()
	entries, err := os.ReadDir(a.Dir)
	if err != nil {
		return
	}
	type file struct {
		name string
		size int64
		mod  time.Time
	}
	var files []file
	var total int64
	for _, e := range entries {
		// Only what fetchImage writes: its pictures and its unfinished temp files.
		if !imageExt(filepath.Ext(e.Name())) && !strings.HasPrefix(e.Name(), ".logo-") {
			continue
		}
		fi, err := e.Info()
		if err != nil || !fi.Mode().IsRegular() {
			continue
		}
		if time.Since(fi.ModTime()) >= artKeep {
			_ = os.Remove(filepath.Join(a.Dir, e.Name()))
			continue
		}
		files = append(files, file{e.Name(), fi.Size(), fi.ModTime()})
		total += fi.Size()
	}
	if total <= a.maxBytes {
		return
	}
	sort.Slice(files, func(i, j int) bool { return files[i].mod.Before(files[j].mod) })
	for _, f := range files {
		if total <= a.maxBytes {
			break
		}
		if os.Remove(filepath.Join(a.Dir, f.name)) == nil {
			total -= f.size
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

// ArtName is the file name, before its extension, that the picture at loc is
// kept under in an Art's folder.
func ArtName(loc string) string { return imageName(loc) }
