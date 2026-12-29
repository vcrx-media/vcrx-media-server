package api

import (
	"context"
	"errors"
	"fmt"
	"io"
	"maps"
	"net/http"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/activity"
	"github.com/pete-builds/vcrx-media-server/server/internal/notify"
	"github.com/pete-builds/vcrx-media-server/server/internal/remux"
)

// beforeStreamRegister, when a test sets it, runs between a stream's session
// check and its registration, the window terminatedSinceCheck closes.
var beforeStreamRegister func(session string)

// sessionFile serves file f, played inside session, so that stopping the
// session cuts it: it registers the stream, checks once registered that the
// session was not stopped just before (terminatedSinceCheck), and fails the
// write in progress when a stop comes later. Every file played in a session
// (a version, a track, an audiobook's file, an extra) goes through it.
func (s *Server) sessionFile(w http.ResponseWriter, r *http.Request, session, name string, mod time.Time, f io.ReadSeeker) {
	ctx, cancel := context.WithCancel(r.Context())
	defer cancel()
	if beforeStreamRegister != nil {
		beforeStreamRegister(session)
	}
	s.streams.add(session, &cancel)
	defer s.streams.remove(session, &cancel)
	if s.terminatedSinceCheck(w, r, session) {
		return
	}
	// A cut (a stop, a terminate, a revoked invite or link) also fails the
	// write in progress, which on a slow or capped connection may hold a
	// whole read buffer of the file.
	_ = streamUntilCancelled(ctx, w, func() error {
		http.ServeContent(w, r, name, mod, ctxReader{ctx: ctx, rs: f})
		return nil
	})
}

// terminatedSinceCheck answers 410 when the session was terminated after the
// handler checked it but before its stream was registered: Terminate writes
// the session's state and then cancels what is registered, so a stream
// registered just after that cancel would otherwise play on. Checking again
// once registered closes the gap: either the cancel reaches the stream, or
// this check sees the terminated state.
func (s *Server) terminatedSinceCheck(w http.ResponseWriter, r *http.Request, session string) bool {
	msg, ok := s.Playback.Terminated(r.Context(), session)
	if ok {
		writeError(w, http.StatusGone, "session_terminated", msg)
	}
	return ok
}

// streamRegistry tracks open file responses by playback session, so stopping a
// session from Activity also cuts off the bytes already flowing to the device.
type streamRegistry struct {
	mu   sync.Mutex
	open map[string]map[*context.CancelFunc]bool
	// converted is each session's one converted (fMP4) stream. Direct play
	// may have several responses open at once (a browser's range requests);
	// a converted stream holds a conversion slot, so a session gets one.
	converted map[string]*context.CancelFunc
}

// addConverted registers a session's converted stream, stopping the one it
// replaces, and reports whether there was one. A seek, a retry or a second
// tab then never needs a second slot.
func (g *streamRegistry) addConverted(session string, cancel *context.CancelFunc) bool {
	g.mu.Lock()
	if g.converted == nil {
		g.converted = map[string]*context.CancelFunc{}
	}
	prev := g.converted[session]
	g.converted[session] = cancel
	g.mu.Unlock()
	if prev != nil {
		(*prev)()
	}
	g.add(session, cancel)
	return prev != nil
}

func (g *streamRegistry) add(session string, cancel *context.CancelFunc) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.open == nil {
		g.open = map[string]map[*context.CancelFunc]bool{}
	}
	if g.open[session] == nil {
		g.open[session] = map[*context.CancelFunc]bool{}
	}
	g.open[session][cancel] = true
}

func (g *streamRegistry) remove(session string, cancel *context.CancelFunc) {
	g.mu.Lock()
	defer g.mu.Unlock()
	delete(g.open[session], cancel)
	if len(g.open[session]) == 0 {
		delete(g.open, session)
	}
	if g.converted[session] == cancel {
		delete(g.converted, session)
	}
}

// sessions lists the playback sessions with an open response.
func (g *streamRegistry) sessions() []string {
	g.mu.Lock()
	defer g.mu.Unlock()
	return slices.Collect(maps.Keys(g.open))
}

// cancel stops every open response for a session and reports how many there were.
func (g *streamRegistry) cancel(session string) int {
	g.mu.Lock()
	defer g.mu.Unlock()
	n := 0
	for c := range g.open[session] {
		(*c)()
		n++
	}
	return n
}

// ctxReader stops a ServeContent copy once its context is cancelled;
// ServeContent itself never looks at the request context.
type ctxReader struct {
	ctx context.Context
	rs  io.ReadSeeker
}

func (c ctxReader) Read(p []byte) (int, error) {
	if err := c.ctx.Err(); err != nil {
		return 0, err
	}
	return c.rs.Read(p)
}

func (c ctxReader) Seek(off int64, whence int) (int64, error) { return c.rs.Seek(off, whence) }

func (s *Server) activityNow(w http.ResponseWriter, r *http.Request) {
	out, err := s.Activity.NowPlaying(r.Context(), s.casts.playing())
	if err != nil {
		s.internal(w, r, err)
		return
	}
	out.OtherStreams = s.unlisted.count()
	if s.Live != nil && s.Live.Streams != nil {
		out.OtherStreams += s.Live.Streams.Running()
	}
	if s.DLNA != nil {
		out.OtherStreams += s.DLNA.Streaming()
	}
	out.StreamCount += out.OtherStreams
	writeJSON(w, http.StatusOK, struct {
		activity.NowPlaying
		Hardware *remux.HardwareStatus `json:"hardware,omitempty"`
	}{out, s.Hardware})
}

// streaming counts a stream with no playback session row here (podcast and
// Live Music Archive audio, a friend's server's title, a file sent outside a
// session: a pre-roll, a trailer, a download), so Activity and deploy.sh's
// "is anyone watching" see it. what names what is played; one person's
// requests for the same thing are one stream. The caller runs the returned
// func when its request ends.
func (s *Server) streaming(r *http.Request, what string) func() {
	return s.unlisted.start(fmt.Sprintf("%d %s", info(r).Session.User.ID, what))
}

// unlistedGrace is how long a stream with no session row still counts after
// its last request ended. Players fetch in pieces: a friend's HLS title a
// segment every few seconds, a podcast or a Live Music Archive track into a
// buffer that plays on for minutes. A deploy waits that much longer.
const unlistedGrace = 5 * time.Minute

// recentStreams counts streams by what they play: one counts while a request
// sends it and for unlistedGrace after the last one ended.
type recentStreams struct {
	mu   sync.Mutex
	open map[string]int
	last map[string]time.Time
	now  func() time.Time // tests set it
}

func (g *recentStreams) clock() time.Time {
	if g.now != nil {
		return g.now()
	}
	return time.Now()
}

func (g *recentStreams) start(key string) func() {
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.open == nil {
		g.open, g.last = map[string]int{}, map[string]time.Time{}
	}
	g.open[key]++
	return func() {
		g.mu.Lock()
		defer g.mu.Unlock()
		if g.open[key]--; g.open[key] <= 0 {
			delete(g.open, key)
		}
		g.last[key] = g.clock()
		g.pruneLocked()
	}
}

// count is how many streams are being sent now or were within unlistedGrace.
func (g *recentStreams) count() int {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.pruneLocked()
	n := len(g.open)
	for k := range g.last {
		if g.open[k] == 0 {
			n++
		}
	}
	return n
}

func (g *recentStreams) pruneLocked() {
	cut := g.clock().Add(-unlistedGrace)
	for k, at := range g.last {
		if !at.After(cut) {
			delete(g.last, k)
		}
	}
}

func (s *Server) activityHistory(w http.ResponseWriter, r *http.Request) {
	refused, _ := strconv.ParseBool(r.URL.Query().Get("include_refused"))
	out, err := s.Activity.History(r.Context(), activity.HistoryFilter{
		UserID: int64(queryInt(r, "user_id", 0)), ItemID: int64(queryInt(r, "item_id", 0)), IncludeRefused: refused,
		Limit: queryInt(r, "limit", 50), Offset: queryInt(r, "offset", 0),
	})
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, out)
}

func (s *Server) activityStats(w http.ResponseWriter, r *http.Request) {
	out, err := s.Activity.Stats(r.Context(), queryInt(r, "days", 30))
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, out)
}

func (s *Server) activityUsers(w http.ResponseWriter, r *http.Request) {
	out, err := s.Activity.Users(r.Context())
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"users": out})
}

func (s *Server) terminateSession(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Message string `json:"message"`
	}
	if r.ContentLength != 0 && !readJSON(w, r, &req) {
		return
	}
	id := r.PathValue("session_id")
	by := info(r).Session.User.Username
	sess, err := s.Activity.Terminate(r.Context(), id, by, clip(strings.TrimSpace(req.Message), 200))
	if errors.Is(err, activity.ErrNotFound) {
		writeError(w, http.StatusNotFound, "not_found", "No open playback session with that id.")
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	cut := s.streams.cancel(id)
	if s.HLS != nil && s.HLS.Stop(id) {
		cut++
	}
	s.Log.Info("playback terminated", "session", id, "by", by, "open_streams", cut)
	if s.Webhooks != nil {
		s.Webhooks.Send(notify.Notice{Event: notify.Terminated, SessionID: id, Username: deref(sess.Username),
			Title: deref(sess.ItemTitle), Device: deref(sess.DeviceName), Decision: sess.Decision, Message: deref(sess.TerminatedMessage),
			PositionMs: sess.PositionMs, PlayedMs: sess.PlayedMs})
	}
	writeJSON(w, http.StatusOK, sess)
}

func deref(p *string) string {
	if p == nil {
		return ""
	}
	return *p
}
