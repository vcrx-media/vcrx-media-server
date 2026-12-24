package live

import (
	"bytes"
	"errors"
	"io"
	"runtime"
	"strings"
	"testing"
	"unsafe"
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

// A large file that is not a guide is still reported as not being one.
func TestParseXMLTVLargeNonGuide(t *testing.T) {
	long := strings.Repeat("x", 2<<20)
	for name, body := range map[string]string{
		"playlist": "#EXTM3U\n" + long,
		"json":     `{"a":"` + long + `"}`,
		"markup":   "<!--" + long + "--><tv></tv>",
	} {
		err := ParseXMLTV(strings.NewReader(body), nil, func(Programme) error { return nil })
		if !errors.Is(err, ErrNotXMLTV) {
			t.Errorf("%s: err %v, want ErrNotXMLTV", name, err)
		}
	}
}

// Nothing after </tv> is parsed, however long or whatever it is.
func TestParseXMLTVStopsAtTheClosingTag(t *testing.T) {
	guide := "<tv>" + progOpen + "x" + progClose + "</tv>"
	for name, tail := range map[string]string{
		"blank space":  strings.Repeat(" \n", 2<<20),
		"second guide": "\n<?xml version=\"1.0\"?>\n<tv>" + strings.Repeat(progOpen+strings.Repeat("x", 64<<10)+progClose, 32) + "</tv>",
	} {
		n := 0
		err := ParseXMLTV(strings.NewReader(guide+tail), nil, func(Programme) error { n++; return nil })
		if err != nil || n != 1 {
			t.Errorf("%s: %d programmes, err %v", name, n, err)
		}
	}
}

// damaged returns a gzipped guide with a wrong checksum, and one cut short of
// its trailer. Both hold the whole document.
func damaged(t *testing.T, guide string) map[string][]byte {
	whole := gz(t, guide)
	wrong := bytes.Clone(whole)
	wrong[len(wrong)-8] ^= 0xff
	return map[string][]byte{"checksum": wrong, "cut off": whole[:len(whole)-8]}
}

func TestParseXMLTVRefusesADamagedGzip(t *testing.T) {
	for name, body := range damaged(t, "<tv>"+progOpen+"x"+progClose+"</tv>") {
		if err := ParseXMLTV(bytes.NewReader(body), nil, func(Programme) error { return nil }); err == nil {
			t.Errorf("%s: read as a good guide", name)
		}
	}
}

// The two bounds, and each one at work. Not parallel: it lowers the total.
func TestGuideBounds(t *testing.T) {
	if maxGuideEntryBytes != 1<<20 || maxGuideBytes != 512<<20 {
		t.Fatalf("bounds: entry %d, total %d", maxGuideEntryBytes, maxGuideBytes)
	}
	read := func(body string) (n int, err error) {
		err = ParseXMLTV(strings.NewReader(body), nil, func(Programme) error { n++; return nil })
		return n, err
	}
	entry := func(size int) string { return "<tv>" + progOpen + strings.Repeat("x", size) + progClose + "</tv>" }
	// 8 KB either side: the decoder reads a little ahead.
	if n, err := read(entry(1<<20 - 8<<10)); err != nil || n != 1 {
		t.Errorf("an entry just under the bound: %d programmes, err %v", n, err)
	}
	if _, err := read(entry(1<<20 + 8<<10)); !errors.Is(err, errGuideEntryTooLarge) {
		t.Errorf("an entry just over the bound: err %v", err)
	}
	whole := maxGuideBytes
	t.Cleanup(func() { maxGuideBytes = whole })
	maxGuideBytes = 1 << 20
	n, err := read("<tv>" + strings.Repeat(progOpen+strings.Repeat("x", 64<<10)+progClose, 32) + "</tv>")
	if err == nil || n >= 16 {
		t.Errorf("a guide over the total: %d programmes, err %v", n, err)
	}
	// What follows </tv> counts toward the total too.
	tail := &filler{n: 8 << 20}
	if err := ParseXMLTV(io.MultiReader(strings.NewReader("<tv></tv>"), tail), nil, nil); err != nil || tail.n < 6<<20 {
		t.Errorf("after </tv>: %d bytes of 8 MiB left unread, err %v", tail.n, err)
	}
}

// A clipped field does not keep the long original alive.
func TestClipToCopies(t *testing.T) {
	s := strings.Repeat("x", 1<<16)
	if got := clipTo(s, 8); got != "xxxxxxxx" || unsafe.StringData(got) == unsafe.StringData(s) {
		t.Errorf("clipTo = %q, still backed by the original: %v", got, unsafe.StringData(got) == unsafe.StringData(s))
	}
}

func TestGuideReadErrorNamesTheLargeEntry(t *testing.T) {
	err := ParseXMLTV(strings.NewReader("<tv>"+progOpen+strings.Repeat("x", 2<<20)+progClose+"</tv>"), nil,
		func(Programme) error { return nil })
	if got := guideReadError(err).Error(); got != errGuideEntryTooLarge.Error() {
		t.Errorf("message %q", got)
	}
}
