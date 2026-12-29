package remux

import (
	"errors"
	"io"
	"os"
	"sync"
	"time"
)

// ffmpeg 8.0 can lock up while it starts a conversion that draws a subtitle:
// its scheduler pauses the input with the video and waits for the one with the
// subtitle, which has already ended (upstream's 133a0bcb13 looks like the
// fix; Ubuntu 26.04's 8.0.1 lacks it). It is a race, about 1 start in 200 under
// load, that none of the arguments tried avoid, and always before the first
// byte is written. So a start that has written nothing for stuckAfter is killed
// and made again, as the next is after half that, since it can lock up too. The
// last of stuckTries has no limit. Players and HLS.Ready give up after 30 s: the
// first limit is long, so a slow start is not taken for a stuck one, and the
// second short, so the last try has time left.
const (
	stuckAfter = 10 * time.Second
	stuckTries = 3
)

const stuckRetry = "ffmpeg wrote nothing while starting to draw a subtitle; starting it again"

var errStuck = errors.New("ffmpeg stopped for writing nothing")

// startLimit is how long try number n (from 1) of o may write nothing, 0 for no
// limit. Only a conversion that draws a subtitle can lock up.
func (s *Service) startLimit(o Options, n int) time.Duration {
	if o.Video == nil || o.Video.Subtitle == nil || n >= stuckTries {
		return 0
	}
	return s.stuckAfter / time.Duration(n)
}

// startWatch kills a process that has written nothing after a time. Written
// and killed exclude each other, so what was killed left nothing behind.
type startWatch struct {
	w     io.Writer
	timer *time.Timer

	mu            sync.Mutex
	wrote, killed bool
}

// watch starts the clock on p. empty, if not nil, is asked when time is up
// whether p has written nothing, for output that does not pass through Write.
func (sw *startWatch) watch(p *os.Process, after time.Duration, empty func() bool) {
	sw.timer = time.AfterFunc(after, func() {
		sw.mu.Lock()
		defer sw.mu.Unlock()
		if !sw.wrote && (empty == nil || empty()) {
			sw.killed = p.Kill() == nil
		}
	})
}

// stuck ends the watch, once p has exited, and reports whether it killed p.
func (sw *startWatch) stuck() bool {
	if sw.timer == nil {
		return false // p never started
	}
	sw.timer.Stop()
	sw.mu.Lock()
	defer sw.mu.Unlock()
	return sw.killed
}

func (sw *startWatch) Write(b []byte) (int, error) {
	sw.mu.Lock()
	killed := sw.killed
	sw.wrote = sw.wrote || !killed
	sw.mu.Unlock()
	if killed {
		return 0, errStuck
	}
	return sw.w.Write(b)
}

// emptyDir reports whether dir holds nothing.
func emptyDir(dir string) bool {
	entries, err := os.ReadDir(dir)
	return err == nil && len(entries) == 0
}
