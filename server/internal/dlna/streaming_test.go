package dlna

import (
	"net/http/httptest"
	"testing"
)

// countingWriter records Streaming() the first time a body is written.
type countingWriter struct {
	*httptest.ResponseRecorder
	s      *Service
	during int
	wrote  bool
}

func (c *countingWriter) Write(b []byte) (int, error) {
	if !c.wrote {
		c.wrote, c.during = true, c.s.Streaming()
	}
	return c.ResponseRecorder.Write(b)
}

// Activity, and deploy.sh through it, asks DLNA how many files it is
// sending: one while a file goes out, none before or after.
func TestStreamingCountsFilesBeingSent(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	if n := f.s.Streaming(); n != 0 {
		t.Fatalf("before: %d", n)
	}
	req := httptest.NewRequest("GET", "http://192.168.1.10:3751/dlna/media/v100.mkv", nil)
	req.RemoteAddr = f.home
	w := &countingWriter{ResponseRecorder: httptest.NewRecorder(), s: f.s}
	f.s.handler.ServeHTTP(w, req)
	if w.Code != 200 || !w.wrote || w.during != 1 {
		t.Errorf("while sending: code %d, wrote %v, Streaming %d; want 200, true, 1", w.Code, w.wrote, w.during)
	}
	if n := f.s.Streaming(); n != 0 {
		t.Errorf("after: %d", n)
	}
}
