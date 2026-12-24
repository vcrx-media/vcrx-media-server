package live

import (
	"errors"
	"io"
	"runtime"
	"strings"
	"testing"
)

// filler yields n bytes of 'x' without holding them.
type filler struct{ n int }

func (f *filler) Read(p []byte) (int, error) {
	if f.n == 0 {
		return 0, io.EOF
	}
	p = p[:min(len(p), f.n)]
	for i := range p {
		p[i] = 'x'
	}
	f.n -= len(p)
	return len(p), nil
}

// heapPeak passes reads through, noting the largest heap seen every MiB.
type heapPeak struct {
	r         io.Reader
	read      int
	base, max uint64
}

func (h *heapPeak) Read(p []byte) (int, error) {
	n, err := h.r.Read(p)
	if h.read += n; h.read >= 1<<20 {
		h.read = 0
		var m runtime.MemStats
		runtime.ReadMemStats(&m)
		h.max = max(h.max, m.HeapAlloc)
	}
	return n, err
}

const (
	progOpen  = `<programme start="20261101200000" stop="20261101210000" channel="a"><title>T</title><desc>`
	progClose = `</desc></programme>`
)

// One huge element is refused without being held in memory, wherever in the
// guide it is huge. Not parallel: it measures the heap.
func TestParseXMLTVBoundsOneEntry(t *testing.T) {
	const big = 64 << 20
	for name, c := range map[string]struct{ head, tail string }{
		"text":      {"<tv>" + progOpen, progClose + "</tv>"},
		"attribute": {`<tv><channel id="`, `"/></tv>`},
		"comment":   {"<tv><!--", "--></tv>"},
		"between":   {"<tv>", "</tv>"},
		"unknown":   {"<tv><extra>", "</extra></tv>"},
		"charset":   {`<?xml version="1.0" encoding="ISO-8859-1"?><tv>` + progOpen, progClose + "</tv>"},
	} {
		runtime.GC()
		var m runtime.MemStats
		runtime.ReadMemStats(&m)
		h := &heapPeak{r: io.MultiReader(strings.NewReader(c.head), &filler{n: big}, strings.NewReader(c.tail)), base: m.HeapAlloc}
		err := ParseXMLTV(h, nil, func(Programme) error { return nil })
		grew := int64(h.max) - int64(h.base)
		t.Logf("%s: heap grew %d MiB, err %v", name, grew>>20, err)
		if !errors.Is(err, errGuideEntryTooLarge) {
			t.Errorf("%s: err %v, want errGuideEntryTooLarge", name, err)
		}
		if grew > 16<<20 {
			t.Errorf("%s: heap grew %d MiB", name, grew>>20)
		}
	}
}

// The bound is per entry: a guide far larger than it, in ordinary entries, is
// read whole.
func TestParseXMLTVBoundIsPerEntry(t *testing.T) {
	entry := progOpen + strings.Repeat("x", 64<<10) + progClose + "\n"
	const entries = 64 // 4 MiB in all
	n := 0
	err := ParseXMLTV(strings.NewReader("<tv>"+strings.Repeat(entry, entries)+"</tv>"), nil, func(Programme) error { n++; return nil })
	if err != nil || n != entries {
		t.Errorf("%d programmes, err %v", n, err)
	}
}

func TestGuideReadErrorNamesTheLargeEntry(t *testing.T) {
	err := ParseXMLTV(strings.NewReader("<tv>"+progOpen+strings.Repeat("x", 2<<20)+progClose+"</tv>"), nil,
		func(Programme) error { return nil })
	if got := guideReadError(err).Error(); got != errGuideEntryTooLarge.Error() {
		t.Errorf("message %q", got)
	}
}
