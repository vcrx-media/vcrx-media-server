package dlna

import (
	"net/http/httptest"
	"testing"
)

// countingWriter records Streaming() when the answer's header is written,
// which a GET and a HEAD both do while the request is being answered.
type countingWriter struct {
	*httptest.ResponseRecorder
	s      *Service
	during int
	wrote  bool
}

func (c *countingWriter) WriteHeader(code int) {
	if !c.wrote {
		c.wrote, c.during = true, c.s.Streaming()
	}
	c.ResponseRecorder.WriteHeader(code)
}

// Activity, and deploy.sh through it, asks DLNA how many files it is
// sending: one while a file goes out, none before or after, none for a HEAD.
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
	head := httptest.NewRequest("HEAD", "http://192.168.1.10:3751/dlna/media/v100.mkv", nil)
	head.RemoteAddr = f.home
	hw := &countingWriter{ResponseRecorder: httptest.NewRecorder(), s: f.s, during: -1}
	f.s.handler.ServeHTTP(hw, head)
	if hw.Code != 200 || !hw.wrote || hw.during != 0 {
		t.Errorf("HEAD: code %d, Streaming %d while answering", hw.Code, hw.during)
	}
}
