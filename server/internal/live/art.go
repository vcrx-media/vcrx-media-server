package live

import (
	"context"
	"errors"
	"io/fs"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/rendercache"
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
	// pruned is when the last sweep finished; sweeping is one running. bytes
	// is the folder's size as the last sweep measured it plus what was written
	// since (near enough: a write during a sweep may be missed until the
	// next), so a write that takes it over maxBytes sweeps at once.
	pruned   time.Time
	sweeping bool
	bytes    int64
	// sweptWrites is what fetches wrote while a sweep ran, added to the
	// sweep's measure at its end so those writes are not lost from bytes.
	sweptWrites int64
}

type artCall struct {
	done chan struct{}
	name string
	err  error
	// waiters is how many callers wait on it (a.mu). When the last goes
	// before a slot frees, gone is closed and the fetch is dropped (#197):
	// nobody would read it.
	waiters int
	started bool
	gone    chan struct{}
	dropped bool
}

// errArtDropped is a fetch every caller left before it started.
var errArtDropped = errors.New("programme artwork: every caller left before the fetch started")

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
	// artSweepRetry is how soon a sweep that could not read the folder runs again.
	artSweepRetry = time.Minute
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
	a.sweepIfDue()
	if name, ok := a.cached(loc); ok {
		return name, nil
	}
	a.mu.Lock()
	if a.failedLately(loc) {
		a.mu.Unlock()
		return "", ErrNotFound
	}
	call := a.inflight[loc]
	if call == nil || call.dropped {
		call = &artCall{done: make(chan struct{}), gone: make(chan struct{})}
		a.inflight[loc] = call
		// The fetch is the link's, not this request's: it finishes for the
		// others waiting even if this caller goes away.
		go a.fetch(loc, call)
	}
	call.waiters++
	a.mu.Unlock()
	select {
	case <-call.done:
		return call.name, call.err
	case <-ctx.Done():
		a.mu.Lock()
		if call.waiters--; call.waiters == 0 && !call.started && !call.dropped {
			call.dropped = true
			close(call.gone)
		}
		a.mu.Unlock()
		return "", ctx.Err()
	}
}

// fetch runs one link's fetch in a slot and hands the result to its
// callers, then sweeps if the write took the folder over its cap: after its
// callers have their answer, so none of them waits on the sweep.
func (a *Art) fetch(loc string, call *artCall) {
	var size int64
	call.name, size, call.err = a.fetchInSlot(loc, call)
	a.mu.Lock()
	if a.inflight[loc] == call {
		delete(a.inflight, loc)
	}
	if errors.Is(call.err, ErrNotFound) {
		a.fail(loc)
	}
	a.bytes += size
	if a.sweeping {
		a.sweptWrites += size
	}
	over := a.bytes > a.maxBytes && !a.sweeping
	if over {
		a.sweeping = true
	}
	a.mu.Unlock()
	close(call.done)
	if over {
		a.sweep()
	}
}

// fetchInSlot fetches loc once a slot is free: the picture's name and size.
// No second check of the failure list is needed here: a link's failure is
// recorded, and its fetch removed from inflight, under the same lock that
// File checks both under, so no fetch of a link that just failed can start.
func (a *Art) fetchInSlot(loc string, call *artCall) (string, int64, error) {
	select {
	case a.slots <- struct{}{}:
	case <-call.gone:
		return "", 0, errArtDropped
	}
	defer func() { <-a.slots }()
	a.mu.Lock()
	if call.dropped {
		a.mu.Unlock()
		return "", 0, errArtDropped
	}
	call.started = true
	a.mu.Unlock()
	// File looked in the folder before taking the lock, so the fetch before
	// this one may have written the picture in between.
	if name, ok := a.cached(loc); ok {
		return name, 0, nil
	}
	if err := os.MkdirAll(a.Dir, 0o750); err != nil {
		return "", 0, err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*artTimeout)
	defer cancel()
	name, err := fetchImage(ctx, a.client, a.Dir, loc)
	if err != nil {
		return "", 0, ErrNotFound
	}
	var size int64
	if fi, err := os.Stat(filepath.Join(a.Dir, name)); err == nil {
		size = fi.Size()
	}
	return name, size, nil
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

// sweepIfDue starts a sweep in the background, at most once an hour, so a
// lookup never waits on one.
func (a *Art) sweepIfDue() {
	a.mu.Lock()
	due := !a.sweeping && time.Since(a.pruned) >= artPruneEvery
	if due {
		a.sweeping = true
	}
	a.mu.Unlock()
	if due {
		go a.sweep()
	}
}

// sweep deletes pictures older than artKeep, then the oldest until the folder
// is under maxBytes, and records the size left. A temp file (.logo-*) is a
// fetch still writing: it never counts toward the cap and is never evicted
// for it, and goes only once artKeep old, which no write lasts. The caller
// has set sweeping.
func (a *Art) sweep() {
	type file struct {
		name string
		size int64
		mod  time.Time
	}
	var files []file
	var total int64
	a.mu.Lock()
	a.sweptWrites = 0
	a.mu.Unlock()
	isTemp := func(name string) bool { return strings.HasPrefix(name, ".logo-") }
	kept, err := rendercache.Sweep(a.Dir, func(fi fs.FileInfo) bool {
		return (imageExt(filepath.Ext(fi.Name())) || isTemp(fi.Name())) && time.Since(fi.ModTime()) >= artKeep
	})
	if err != nil {
		// Unreadable now (#197): keep the count as it was and try again in a
		// minute, rather than record an empty folder swept just now, which
		// left the cap unenforced for an hour.
		a.mu.Lock()
		a.sweeping, a.pruned = false, time.Now().Add(artSweepRetry-artPruneEvery)
		a.mu.Unlock()
		return
	}
	for _, fi := range kept {
		if imageExt(filepath.Ext(fi.Name())) && !isTemp(fi.Name()) {
			files = append(files, file{fi.Name(), fi.Size(), fi.ModTime()})
			total += fi.Size()
		}
	}
	if total > a.maxBytes {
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
	a.mu.Lock()
	a.bytes, a.sweeping, a.pruned = total+a.sweptWrites, false, time.Now()
	a.mu.Unlock()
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
