package api

import (
	"cmp"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"maps"
	"net/http"
	"net/url"
	"regexp"
	"slices"
	"strconv"
	"sync"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/playback"
	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

// Google Cast (docs/CAST.md). A Cast device cannot send a sign-in, so the
// phone asks for a ticket: a random value in the URL that reads one playback
// session's stream, its text subtitles and its title's artwork, and nothing
// else. Every use asks again whether the sign-in that made it still holds, the
// session is still open and the policy still allows the title. Tickets are kept
// in memory only, as hashes, so a restart ends them all.

const (
	castPrefix = "/api/v1/cast/"
	// castTicketLife is long enough for a film paused over an evening.
	castTicketLife = 12 * time.Hour
	// castTicketsPerSession: a phone that lost its ticket asks for another
	// while the TV still plays from the first.
	castTicketsPerSession = 4
)

// castRecheck is how often an answer still being sent asks again whether its
// ticket holds.
const castRecheck = 30 * time.Second

// castCheckLimit is how long one such check may take before it has failed.
const castCheckLimit = 10 * time.Second

// castQuiet is how long a session counts as playing after a Cast device last
// read it: a TV reads ahead and then pauses.
const castQuiet = 5 * time.Minute

type castTicket struct {
	key     [sha256.Size]byte // the secret's hash, its name in castTickets
	session string            // the playback session
	user    int64
	signIn  auth.SessionKey // started it and asked for the ticket
	expires time.Time
}

type castTickets struct {
	mu  sync.Mutex
	all map[[sha256.Size]byte]castTicket
	// read is when a Cast device last read each session. It needs no place in
	// the database: after a restart no ticket opens anything.
	read map[string]time.Time
	// Tests set these.
	now     func() time.Time
	recheck time.Duration
}

func (c *castTickets) clock() time.Time {
	if c.now != nil {
		return c.now()
	}
	return time.Now()
}

// issue makes a ticket and forgets the expired ones and, beyond
// castTicketsPerSession, the session's oldest.
func (c *castTickets) issue(session string, user int64, signIn auth.SessionKey) (string, time.Time) {
	b := make([]byte, 32)
	_, _ = rand.Read(b)
	secret := base64.RawURLEncoding.EncodeToString(b)
	c.mu.Lock()
	defer c.mu.Unlock()
	now := c.clock()
	n := 0
	var oldest [sha256.Size]byte
	var first time.Time
	for k, t := range c.all {
		switch {
		case !now.Before(t.expires):
			delete(c.all, k)
		case t.session == session:
			if n++; first.IsZero() || t.expires.Before(first) {
				oldest, first = k, t.expires
			}
		}
	}
	if n >= castTicketsPerSession {
		delete(c.all, oldest)
	}
	if c.all == nil {
		c.all = map[[sha256.Size]byte]castTicket{}
	}
	t := castTicket{key: sha256.Sum256([]byte(secret)), session: session, user: user, signIn: signIn, expires: now.Add(castTicketLife)}
	c.all[t.key] = t
	return secret, t.expires
}

func (c *castTickets) find(secret string) (castTicket, bool) {
	return c.get(sha256.Sum256([]byte(secret)))
}

// get is a ticket that has neither expired nor made way for a newer one.
func (c *castTickets) get(key [sha256.Size]byte) (castTicket, bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	t, ok := c.all[key]
	return t, ok && c.clock().Before(t.expires)
}

// reads notes that a Cast device reads the session now.
func (c *castTickets) reads(session string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.read == nil {
		c.read = map[string]time.Time{}
	}
	c.read[session] = c.clock()
}

// playing is the sessions that a Cast device has read within castQuiet. It
// forgets the others.
func (c *castTickets) playing() []string {
	c.mu.Lock()
	defer c.mu.Unlock()
	maps.DeleteFunc(c.read, func(_ string, at time.Time) bool { return c.clock().Sub(at) > castQuiet })
	return slices.Collect(maps.Keys(c.read))
}

// startCast gives the caller a ticket for an open session that this same
// sign-in started.
func (s *Server) startCast(w http.ResponseWriter, r *http.Request) {
	ri := info(r)
	if !limiterLAN(ri.IP) {
		writeError(w, http.StatusForbidden, "lan_only", "Casting works only on the server's own home network.")
		return
	}
	id := r.PathValue("session_id")
	ss, err := s.Playback.ForStream(r.Context(), ri.Session.User.ID, id)
	if err == nil {
		var ok bool
		if ok, err = s.canPlaySession(r.Context(), ri.Policy, ss); err == nil && (!ok || ss.AuthSessionID != ri.Session.ID) {
			err = playback.ErrSessionNotFound
		}
	}
	switch {
	case errors.Is(err, playback.ErrSessionNotFound):
		writeError(w, http.StatusNotFound, "not_found", "Unknown playback session.")
		return
	case err != nil:
		s.internal(w, r, err)
		return
	case ss.Ended:
		writeError(w, http.StatusConflict, "session_ended", "That playback session has already ended. Start a new one.")
		return
	case ss.Decision != playback.DirectPlay && (!ss.Caps.HLSStream || s.HLS == nil):
		// It plays as one long MP4, which a ticket does not open. The phone asks for
		// HLS, so there this means a server that makes none.
		writeError(w, http.StatusConflict, "cast_needs_hls", "The server cannot prepare this title for a Cast device.")
		return
	}
	secret, expires := s.casts.issue(id, ri.Session.User.ID, ri.Session.Key)
	writeJSON(w, http.StatusCreated, map[string]any{"base_url": castPrefix + secret, "expires_at": expires.UnixMilli()})
}

// errCastEnded means a ticket no longer opens anything.
var errCastEnded = errors.New("the ticket has ended")

// castCheck asks everything a ticket depends on again.
func (s *Server) castCheck(ctx context.Context, t castTicket) (auth.Session, policy.Policy, playback.StreamSession, error) {
	var ss playback.StreamSession
	sess, err := s.Auth.ByKey(ctx, t.signIn)
	if errors.Is(err, auth.ErrInvalidToken) || (err == nil && sess.User.ID != t.user) {
		return sess, policy.Policy{}, ss, errCastEnded
	}
	if err != nil {
		return sess, policy.Policy{}, ss, err
	}
	pol, err := policy.Load(ctx, s.DB, sess.User.ID, sess.User.IsAdmin)
	if err != nil {
		return sess, pol, ss, err
	}
	ss, err = s.Playback.ForStream(ctx, t.user, t.session)
	if errors.Is(err, playback.ErrSessionNotFound) || (err == nil && ss.Ended) {
		return sess, pol, ss, errCastEnded
	}
	if err != nil {
		return sess, pol, ss, err
	}
	ok, err := s.canPlaySession(ctx, pol, ss)
	if err == nil && !ok {
		err = errCastEnded
	}
	return sess, pol, ss, err
}

// castHeaders let the page a Cast device runs, which comes from Google, read
// the answer. Google asks for the origin itself and not "*". No cookie or
// sign-in is ever read on these routes, so any origin may be told: the ticket
// is the permission.
func castHeaders(w http.ResponseWriter, r *http.Request) {
	h := w.Header()
	h.Set("Referrer-Policy", "no-referrer")
	h.Add("Vary", "Origin")
	if origin := r.Header.Get("Origin"); origin != "" {
		h.Set("Access-Control-Allow-Origin", origin)
		h.Set("Access-Control-Allow-Methods", "GET, HEAD")
		h.Set("Access-Control-Allow-Headers", "Content-Type, Accept-Encoding, Range")
		h.Set("Access-Control-Expose-Headers", "Content-Length, Content-Range, Accept-Ranges, Retry-After")
	}
}

// castPreflight answers a browser's question before a request with a Range
// header. It is the same for every path and says nothing about the ticket.
func castPreflight(w http.ResponseWriter, r *http.Request) {
	castHeaders(w, r)
	w.Header().Set("Access-Control-Max-Age", "600")
	w.WriteHeader(http.StatusNoContent)
}

// castGate stands in for sign-in on the ticket's routes, and then runs the
// handler as the person who asked for the ticket, under their policy.
func (s *Server) castGate(w http.ResponseWriter, r *http.Request, next http.HandlerFunc) {
	castHeaders(w, r)
	ri := info(r)
	if !limiterLAN(ri.IP) {
		writeError(w, http.StatusForbidden, "lan_only", "Casting works only on the server's own home network.")
		return
	}
	t, ok := s.casts.find(r.PathValue("ticket"))
	var err error
	if ok {
		ri.Session, ri.Policy, _, err = s.castCheck(r.Context(), t)
	}
	if !ok || errors.Is(err, errCastEnded) {
		writeError(w, http.StatusNotFound, "not_found", "Not found.")
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	ri.Authed = true
	r.SetPathValue("session_id", t.session)
	s.castAlive(r.Context(), t)
	// One answer may be sent for as long as the film runs.
	ctx, cancel := context.WithCancel(r.Context())
	defer cancel()
	go s.castWatch(ctx, cancel, t)
	_ = streamUntilCancelled(ctx, w, func() error {
		next(&castWriter{ResponseWriter: w, ctx: ctx}, r.WithContext(ctx))
		return nil
	})
}

// castWriter sends no more of an answer once its ticket has ended, whatever
// the handler copies from. A write that is already waiting for a slow TV is
// ended by streamUntilCancelled.
type castWriter struct {
	http.ResponseWriter
	ctx context.Context
}

func (c *castWriter) Write(b []byte) (int, error) {
	if err := c.ctx.Err(); err != nil {
		return 0, err
	}
	return c.ResponseWriter.Write(b)
}

func (c *castWriter) Unwrap() http.ResponseWriter { return c.ResponseWriter }

// castOver says whether a check ends the answer. A check that could not be
// made is forgiven once, so one busy moment does not stop a film; a second in
// a row ends it, because nobody can say the ticket still holds.
func castOver(err error, failed *int) bool {
	if err == nil {
		*failed = 0
		return false
	}
	*failed++
	return errors.Is(err, errCastEnded) || *failed > 1
}

// castWatch ends an answer still being sent once its ticket no longer holds.
func (s *Server) castWatch(ctx context.Context, cancel context.CancelFunc, t castTicket) {
	tick := time.NewTicker(cmp.Or(s.casts.recheck, castRecheck))
	defer tick.Stop()
	failed := 0
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
		err := errCastEnded
		if _, ok := s.casts.get(t.key); ok {
			check, done := context.WithTimeout(ctx, castCheckLimit)
			_, _, _, err = s.castCheck(check, t)
			done()
		}
		if castOver(err, &failed) {
			if !errors.Is(err, errCastEnded) && ctx.Err() == nil {
				s.Log.Warn("cast: stopped a stream whose ticket cannot be checked", "session", t.session, "err", err)
			}
			cancel()
			return
		}
		if err == nil {
			s.castAlive(ctx, t)
		}
	}
}

// castAlive keeps the session open, and in Activity, while the TV reads its stream, also when
// the phone has gone and reports nothing.
func (s *Server) castAlive(ctx context.Context, t castTicket) {
	s.casts.reads(t.session)
	if err := s.Playback.KeepAlive(ctx, t.session); err != nil && ctx.Err() == nil {
		s.Log.Warn("cast: keep the session open", "session", t.session, "err", err)
	}
}

// castSession is the session castGate has just checked.
func (s *Server) castSession(w http.ResponseWriter, r *http.Request) (playback.StreamSession, bool) {
	ss, err := s.Playback.ForStream(r.Context(), info(r).Session.User.ID, r.PathValue("session_id"))
	if err != nil {
		s.internal(w, r, err)
		return ss, false
	}
	return ss, true
}

// castFile is the file of a session that plays it directly.
func (s *Server) castFile(w http.ResponseWriter, r *http.Request) {
	ss, ok := s.castSession(w, r)
	if !ok {
		return
	}
	if ss.Decision != playback.DirectPlay {
		writeError(w, http.StatusNotFound, "not_found", "This session is converted: play its HLS stream.")
		return
	}
	r.URL = &url.URL{Path: r.URL.Path, RawQuery: url.Values{"session": {r.PathValue("session_id")}}.Encode()}
	if ss.ExtraID != 0 {
		r.SetPathValue("extra_id", strconv.FormatInt(ss.ExtraID, 10))
		s.streamExtra(w, r)
		return
	}
	r.SetPathValue("version_id", strconv.FormatInt(ss.VersionID, 10))
	s.streamVersion(w, r)
}

// castSubtitle is one of the session's text subtitles as WebVTT. A converted
// stream starts at zero wherever in the film it began; start_ms is where, so
// the subtitles start there too.
func (s *Server) castSubtitle(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "stream_id")
	if !ok {
		return
	}
	ss, ok := s.castSession(w, r)
	if !ok {
		return
	}
	if ss.VersionID == 0 { // a trailer's session: it has no subtitles
		writeError(w, http.StatusNotFound, "not_found", "Not found.")
		return
	}
	s.serveSubtitle(w, r, id, ss.VersionID, true, -max(0, int64(queryInt(r, "start_ms", 0))))
}

// castArtwork is a picture of the title the session plays.
func (s *Server) castArtwork(w http.ResponseWriter, r *http.Request) {
	ss, ok := s.castSession(w, r)
	if !ok {
		return
	}
	item := ss.ItemID
	if ss.ExtraID != 0 {
		// A trailer's session names no title: its pictures are its film's.
		x, err := s.Catalog.ExtraForPlayback(r.Context(), info(r).Policy, ss.ExtraID)
		if err != nil {
			s.notFoundOr(w, r, err)
			return
		}
		item = x.ItemID
	}
	r.SetPathValue("item_id", strconv.FormatInt(item, 10))
	s.artwork(w, r)
}

// castSecret is the shape of a ticket.
var castSecret = regexp.MustCompile(`[A-Za-z0-9_-]{43,}`)

// logPath is a request's path as it may be logged. A ticket is left out by its
// shape and wherever it stands, not by the route: a path with a double slash or
// a dot segment is answered with a redirect to the route, so it holds a ticket
// that works too.
func logPath(r *http.Request) string { return castSecret.ReplaceAllString(r.URL.Path, "-") }
