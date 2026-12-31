package api

import (
	"bytes"
	"encoding/json"
	"errors"
	"net/http"
	"slices"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
	"github.com/pete-builds/vcrx-media-server/server/internal/remote"
)

// Server-sent events for the phone remote: one long response per TV and per
// controller, with ordinary POSTs the other way.

type eventStream struct {
	w  http.ResponseWriter
	rc *http.ResponseController
	// deadline is when an event sent now must have left.
	deadline func() time.Time
}

func (s *Server) newEventStream(w http.ResponseWriter) *eventStream {
	e := &eventStream{w: w, rc: http.NewResponseController(w), deadline: s.RemoteHub.WriteDeadline}
	h := w.Header()
	h.Set("Content-Type", "text/event-stream")
	// no-transform and X-Accel-Buffering stop a proxy from compressing or
	// collecting events.
	h.Set("Cache-Control", "no-store, no-transform")
	h.Set("X-Accel-Buffering", "no")
	w.WriteHeader(http.StatusOK)
	return e
}

func (e *eventStream) send(event string, v any) error {
	data, err := json.Marshal(v)
	if err != nil {
		return err
	}
	var b bytes.Buffer
	b.WriteString("event: " + event + "\ndata: ")
	b.Write(data)
	b.WriteString("\n\n")
	_ = e.rc.SetWriteDeadline(e.deadline())
	if _, err := e.w.Write(b.Bytes()); err != nil {
		return err
	}
	if err := e.rc.Flush(); err != nil {
		return err
	}
	// The connection may carry other requests afterwards.
	if err := e.rc.SetWriteDeadline(time.Time{}); !errors.Is(err, http.ErrNotSupported) {
		return err
	}
	return nil
}

func (e *eventStream) ping() error {
	return e.send("ping", map[string]int64{"now": time.Now().UnixMilli()})
}

// refreshStream checks an open stream's sign-in again, as every new request
// would be, and reads its policy afresh. An error ends the stream:
// auth.ErrInvalidToken when the sign-in has ended.
func (s *Server) refreshStream(r *http.Request) (*reqInfo, error) {
	old := info(r)
	tok, _ := sessionToken(r)
	sess, err := s.Auth.Authenticate(r.Context(), tok, old.IP)
	if err != nil {
		return nil, err
	}
	if sess.Key != old.Session.Key {
		return nil, auth.ErrInvalidToken
	}
	pol, err := policy.Load(r.Context(), s.DB, sess.User.ID, sess.User.IsAdmin)
	if err != nil {
		return nil, err
	}
	return &reqInfo{IP: old.IP, Session: sess, Policy: pol, Authed: true}, nil
}

func streamRefused(w http.ResponseWriter) {
	w.Header().Set("Retry-After", "30")
	writeError(w, http.StatusServiceUnavailable, "too_many_streams", "Too many remote control connections are open. Try again shortly.")
}

// remoteEvents is a controller's stream: the whole list of its TVs, sent again
// whenever it changes.
func (s *Server) remoteEvents(w http.ResponseWriter, r *http.Request) {
	ri := info(r)
	watch, err := s.RemoteHub.Watch(ri.Session.Key, ri.Session.User.ID)
	if err != nil {
		streamRefused(w)
		return
	}
	defer s.RemoteHub.Unwatch(watch)
	e := s.newEventStream(w)
	t := s.RemoteHub.Ticker()
	defer t.Stop()
	var sent []byte
	for {
		// Signed out while the stream was open, a controller learns nothing
		// more: checked before every look, not only on the tick.
		ri, err := s.refreshStream(r)
		if err != nil {
			return
		}
		ps, err := s.remotesOf(r.Context(), ri.Session.Key)
		if err != nil {
			return
		}
		tvs := make([]auth.SessionKey, 0, len(ps))
		for _, p := range ps {
			tvs = append(tvs, p.TV.Session)
		}
		s.RemoteHub.Follow(watch, tvs)
		snap, err := s.remoteSnapshot(r.Context(), ri, ps)
		if err != nil {
			return
		}
		b, err := json.Marshal(snap.Devices)
		if err != nil {
			return
		}
		if bytes.Equal(b, sent) {
			err = e.ping()
		} else {
			err = e.send("devices", snap)
			sent = b
		}
		if err != nil {
			return
		}
		select {
		case <-r.Context().Done():
			return
		case <-watch.Done():
			return
		case <-watch.Changed():
		case <-t.C:
		}
	}
}

// tvEvents is a TV's stream: hello, then commands as they come and the list of
// paired phones when it changes. Holding it open is what lets the TV be
// controlled.
func (s *Server) tvEvents(w http.ResponseWriter, r *http.Request) {
	ri := info(r)
	tv, err := s.RemoteHub.ConnectTV(ri.Session.Key, ri.Session.User.ID)
	if err != nil {
		streamRefused(w)
		return
	}
	defer s.RemoteHub.DisconnectTV(tv)
	phones, err := s.phonesOf(r)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	e := s.newEventStream(w)
	if err := e.send("hello", map[string]any{"connection": tv.Connection, "now": time.Now().UnixMilli(),
		"report_every_ms": remote.ReportEvery.Milliseconds(), "phones": phones}); err != nil {
		return
	}
	// tellPhones sends the list if it changed. False ends the stream.
	tellPhones := func() bool {
		now, err := s.phonesOf(r)
		if err != nil || slices.Equal(now, phones) {
			return err == nil
		}
		phones = now
		return e.send("phones", map[string]any{"phones": phones}) == nil
	}
	t := s.RemoteHub.Ticker()
	defer t.Stop()
	for {
		select {
		case <-r.Context().Done():
			return
		case <-tv.Done():
			return
		case c := <-tv.Commands():
			if !s.mayObey(r.Context(), ri.Session.Key, c) {
				// Whoever waits for its answer need not wait on.
				s.RemoteHub.Answered(ri.Session.Key, c.ID, remote.Answer{})
				continue
			}
			if !s.RemoteHub.Due(tv, c) {
				continue
			}
			if err := e.send("command", c); err != nil {
				return
			}
		case <-tv.Changed():
			if !tellPhones() {
				return
			}
		case <-t.C:
			if _, err := s.refreshStream(r); err != nil || !s.RemoteHub.Fresh(tv) {
				return
			}
			// A phone that signed out, expired or changed profile went
			// without a word to the hub.
			if !tellPhones() {
				return
			}
			if err := e.ping(); err != nil {
				return
			}
		}
	}
}
