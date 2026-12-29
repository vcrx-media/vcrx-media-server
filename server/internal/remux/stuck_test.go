package remux

import (
	"bytes"
	"context"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"testing"
	"time"
)

// inTurn is an "ffmpeg" that runs the nth of tries the nth time, and the last
// from then on. runs gets a line for each. out is the command's last argument.
func inTurn(t *testing.T, tries ...string) (ffmpeg, runs string) {
	t.Helper()
	if runtime.GOOS == "windows" {
		t.Skip("needs /bin/sh")
	}
	dir := t.TempDir()
	ffmpeg, runs = filepath.Join(dir, "ffmpeg"), filepath.Join(dir, "runs")
	script := "#!/bin/sh\nfor out; do :; done\necho run >> '" + runs + "'\ncase $(wc -l < '" + runs + "' | tr -d ' ') in\n"
	for i, try := range tries {
		n := strconv.Itoa(i + 1)
		if i == len(tries)-1 {
			n = "*"
		}
		script += n + ") " + try + "\n;;\n"
	}
	script += "esac\n"
	if err := os.WriteFile(ffmpeg, []byte(script), 0o700); err != nil {
		t.Fatal(err)
	}
	return ffmpeg, runs
}

func subtitled() Options {
	return Options{Path: "x", AudioIndex: -1, Video: &Video{Subtitle: &Subtitle{Codec: pgsCodec, Sidecar: "x.sup"}}}
}

const testStuckAfter = 500 * time.Millisecond

func TestStuckStartIsMadeAgain(t *testing.T) {
	const stuck, slow = "exec sleep 60", "sleep 2; printf slow"
	plain := Options{Path: "x", AudioIndex: -1, Video: &Video{}}
	for _, c := range []struct {
		name     string
		tries    []string
		o        Options
		out, err string
		runs     int
	}{
		{"stuck once", []string{stuck, "printf again"}, subtitled(), "again", "", 2},
		{"stuck twice, and the last may be slow", []string{stuck, stuck, slow}, subtitled(), "slow", "", 3},
		{"slow after its first byte", []string{"printf a; sleep 1; printf b", "printf again"}, subtitled(), "ab", "", 1},
		{"a failure is not a stuck start", []string{"echo broken >&2; exit 1", "printf again"}, subtitled(), "", "broken", 1},
		{"no subtitle, no limit", []string{slow, "printf again"}, plain, "slow", "", 1},
	} {
		t.Run(c.name, func(t *testing.T) {
			ff, runs := inTurn(t, c.tries...)
			s := New(ff, "ffprobe", 1, nil)
			s.stuckAfter = testStuckAfter
			var out bytes.Buffer
			err := s.Stream(context.Background(), &out, c.o)
			if (err == nil) != (c.err == "") || (err != nil && !strings.Contains(err.Error(), c.err)) {
				t.Errorf("err %v, want %q", err, c.err)
			}
			if out.String() != c.out {
				t.Errorf("the client got %q, want %q", out.String(), c.out)
			}
			if got := len(strings.Fields(ran(t, runs))); got != c.runs {
				t.Errorf("%d runs, want %d", got, c.runs)
			}
			if len(s.tsem) != 0 {
				t.Error("the transcode slot was not given back")
			}
		})
	}
}

// A viewer who leaves a stuck start does not get another.
func TestStuckStartEndsWithTheViewer(t *testing.T) {
	ff, runs := inTurn(t, "exec sleep 60", "printf again")
	s := New(ff, "ffprobe", 1, nil)
	ctx, cancel := context.WithTimeout(context.Background(), testStuckAfter)
	defer cancel()
	var out bytes.Buffer
	if err := s.Stream(ctx, &out, subtitled()); err != nil || out.Len() != 0 {
		t.Fatalf("err %v, %d bytes", err, out.Len())
	}
	if got := ran(t, runs); got != "run" {
		t.Fatalf("runs %q, want one", got)
	}
}

// The last try must have time to answer before a player gives up.
func TestStuckLimitsLeaveTimeForTheLastTry(t *testing.T) {
	h, _ := newHLS(t, "ffmpeg", 1)
	if first := h.svc.startLimit(subtitled(), 1); first < 10*time.Second {
		t.Errorf("a slow first try is stopped after %s", first)
	}
	var spent time.Duration
	for try := 1; try < stuckTries; try++ {
		limit := h.svc.startLimit(subtitled(), try)
		if limit <= 0 {
			t.Fatalf("try %d has no limit", try)
		}
		spent += limit
	}
	if spent > h.Ready/2 {
		t.Errorf("%s spent before the last try, of the %s a player waits", spent, h.Ready)
	}
	if last := h.svc.startLimit(subtitled(), stuckTries); last != 0 {
		t.Errorf("the last try is limited to %s", last)
	}
}

func TestNoFFmpegIsAnError(t *testing.T) {
	s := New(filepath.Join(t.TempDir(), "none"), "ffprobe", 1, nil)
	if err := s.Stream(context.Background(), &bytes.Buffer{}, subtitled()); err == nil {
		t.Fatal("no error")
	}
}

func TestHLSStuckStartIsMadeAgain(t *testing.T) {
	const list = `{ echo "#EXTM3U"; echo "#EXTINF:4,"; echo "#EXT-X-ENDLIST"; } > "$out"`
	for _, c := range []struct {
		name  string
		tries []string
		runs  int
	}{
		{"stuck once", []string{"exec sleep 60", list}, 2},
		{"stuck twice, and the last may be slow", []string{"exec sleep 60", "exec sleep 60", "sleep 2; " + list}, 3},
		{"slow after its first file", []string{`: > "$(dirname "$out")/init.mp4"; sleep 1; ` + list, list}, 1},
	} {
		t.Run(c.name, func(t *testing.T) {
			ff, runs := inTurn(t, c.tries...)
			h, _ := newHLS(t, ff, 1)
			h.svc.stuckAfter = testStuckAfter
			h.Ready = 10 * time.Second
			run, err := h.Start(context.Background(), sessA, subtitled())
			if err != nil {
				t.Fatal(err)
			}
			if pl, err := h.Playlist(context.Background(), sessA, run); err != nil || !strings.Contains(string(pl), "#EXTINF") {
				t.Errorf("playlist %q %v", pl, err)
			}
			if got := len(strings.Fields(ran(t, runs))); got != c.runs {
				t.Errorf("%d runs, want %d", got, c.runs)
			}
		})
	}
}
