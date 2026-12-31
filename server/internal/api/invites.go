package api

import (
	"context"
	"encoding/base64"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/netip"
	"strconv"
	"strings"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/activity"
	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/invites"
	"github.com/pete-builds/vcrx-media-server/server/internal/playback"
)

// Invited devices (milestone 9, item 1): the invite is the account. An admin
// mints a link or QR code with a scope, or approves a TV's pairing code from
// a phone; the device becomes its own principal under the same policy path as
// everyone else. See package invites for the model and the pairing flow.

// scopeJSON is the scope form: what the device sees and for how long.
type scopeJSON struct {
	Name           string  `json:"name"`
	LibraryIDs     []int64 `json:"library_ids"`
	MaxResolution  string  `json:"max_resolution"`
	AllowTranscode bool    `json:"allow_transcode"`
	ExpiresInDays  int     `json:"expires_in_days"`
}

func (j scopeJSON) scope() (invites.Scope, error) {
	if j.ExpiresInDays < 1 || j.ExpiresInDays > 365 {
		return invites.Scope{}, errors.New("an invite lasts 1 to 365 days")
	}
	return invites.Scope{LibraryIDs: j.LibraryIDs, MaxResolution: j.MaxResolution, AllowTranscode: j.AllowTranscode,
		ExpiresAt: time.Now().Add(time.Duration(j.ExpiresInDays) * 24 * time.Hour).UnixMilli()}, nil
}

// origin is this server as the client reached it, for links a phone opens.
// The Host has passed checkHost, so it is an address or an allowed name.
func (s *Server) origin(r *http.Request) string {
	if s.isHTTPS(r) {
		return "https://" + r.Host
	}
	return "http://" + r.Host
}

// isHTTPS reports whether the client reached this server over HTTPS: directly,
// or through a trusted proxy that says so in X-Forwarded-Proto. Anyone else's
// X-Forwarded-Proto is ignored.
func (s *Server) isHTTPS(r *http.Request) bool {
	if r.TLS != nil {
		return true
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return false
	}
	a, err := netip.ParseAddr(host)
	return err == nil && s.trusted(a.Unmap()) && strings.EqualFold(r.Header.Get("X-Forwarded-Proto"), "https")
}

// limited answers 429 when key is locked out.
func limited(w http.ResponseWriter, l *auth.Limiter, key, what string) bool {
	if ok, wait := l.Allowed(key); !ok {
		w.Header().Set("Retry-After", strconv.Itoa(int(wait.Seconds())+1))
		writeError(w, http.StatusTooManyRequests, "rate_limited", fmt.Sprintf("Too many %s. Try again in %d minutes.", what, int(wait.Minutes())+1))
		return true
	}
	return false
}

func inviteKey(ip string) string { return "invite:" + auth.IPKey(ip) }

// redeemInvite spends one of an invite's devices and signs the caller in as it.
// A device that already joined with this invite stays signed in as itself, so a
// friend who keeps the link as a bookmark does not use it up. It keeps the very
// session it came with: one that replaced it could be lost with the answer, and
// a used up link would not let the device back in.
func (s *Server) redeemInvite(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Invite string     `json:"invite"`
		Device deviceJSON `json:"device"`
		Cookie bool       `json:"cookie"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.Cookie && r.Header.Get(csrfHeader) == "" {
		// The answer plants a session cookie: as for the picker, a page on
		// another site must not be able to post an invite here and sign
		// this browser in as someone else's device.
		writeError(w, http.StatusForbidden, "csrf", "Missing the "+csrfHeader+" header.")
		return
	}
	ip := info(r).IP
	if limited(w, s.Limiter, inviteKey(ip), "invalid invites") {
		return
	}
	dev := req.Device.device()
	secret := clip(req.Invite, 128)
	d, token, sess, err := s.rejoin(r, secret, ip)
	again := token != ""
	if err == nil && !again {
		d, err = s.Invites.Redeem(r.Context(), secret, dev, ip)
	}
	if errors.Is(err, invites.ErrInvalid) {
		s.Limiter.Fail(inviteKey(ip))
		s.Log.Warn("invite refused", "ip", ip)
		// The same words whether the link never existed or is used up.
		writeError(w, http.StatusUnauthorized, "invalid_invite", "This invite link does not work. Ask the owner for a new link.")
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	if !again {
		if token, sess, err = s.Auth.SignInDevice(r.Context(), d.UserID, d.ID, d.Scope.ExpiresAt, dev, ip); err != nil {
			s.internal(w, r, err)
			return
		}
	}
	s.Log.Info("login", "user", sess.User.Username, "device_token", d.ID, "name", d.Name, "ip", ip, "device", dev.Name,
		"client", dev.Client, "method", "invite", "again", again)
	// A lent tape's device is told "Be kind, rewind." when the loan is over,
	// which needs its session known to the loan.
	var loan *meLoan
	if s.Loans != nil {
		if err := s.Loans.RememberSession(r.Context(), d.ID, token); err != nil {
			s.internal(w, r, err)
			return
		}
		if loan, err = s.borrowerLoan(r.Context(), d.ID); err != nil {
			s.internal(w, r, err)
			return
		}
	}
	if req.Cookie {
		s.setSessionCookie(w, r, token)
	}
	writeJSON(w, http.StatusOK, map[string]any{"token": token, "expires_at": sess.ExpiresAt, "user": toUserJSON(sess.User), "device": d,
		"loan": loan})
}

// rejoin is the invited device already signed in on this request, when it
// joined with this same invite, with its session and that session's token ("" when
// it is not). The route is public, so the session is read here; a cookie counts
// only with the client header, as on every other write.
func (s *Server) rejoin(r *http.Request, secret, ip string) (invites.Device, string, auth.Session, error) {
	tok, viaCookie := sessionToken(r)
	if tok == "" || (viaCookie && r.Header.Get(csrfHeader) == "") {
		return invites.Device{}, "", auth.Session{}, nil
	}
	sess, err := s.Auth.Authenticate(r.Context(), tok, ip)
	if errors.Is(err, auth.ErrInvalidToken) || (err == nil && sess.TokenID == 0) {
		return invites.Device{}, "", auth.Session{}, nil
	}
	if err != nil {
		return invites.Device{}, "", auth.Session{}, err
	}
	d, ok, err := s.Invites.Rejoin(r.Context(), secret, sess.TokenID)
	if err != nil || !ok {
		return invites.Device{}, "", auth.Session{}, err
	}
	return d, tok, sess, nil
}

func pairKey(kind, ip string) string { return "pair-" + kind + ":" + auth.IPKey(ip) }

// pairStart is a TV asking to pair. Every start counts against the TV's
// address, so nobody can churn through user codes or fill the table.
func (s *Server) pairStart(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Device deviceJSON `json:"device"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	ip := info(r).IP
	if limited(w, s.PairLimiter, pairKey("start", ip), "pairing codes from this address") {
		return
	}
	s.PairLimiter.Fail(pairKey("start", ip))
	deviceCode, p, err := s.Pairings.Start(req.Device.device(), ip)
	if errors.Is(err, invites.ErrTooManyPairings) {
		writeError(w, http.StatusServiceUnavailable, "too_many_pairings", err.Error())
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	link := s.origin(r) + "/#/pair/" + p.UserCode
	png, err := invites.QRPNG(link)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	s.Log.Info("pairing started", "ip", ip, "device", p.Device.Name)
	writeJSON(w, http.StatusOK, map[string]any{
		"device_code": deviceCode, "user_code": invites.FormatCode(p.UserCode), "verification_url": link,
		"qr_png":     base64.StdEncoding.EncodeToString(png),
		"expires_in": int(invites.PairingTTL.Seconds()), "interval": int(invites.PollInterval.Seconds()),
	})
}

// pairPoll is the TV asking whether a phone approved it yet.
func (s *Server) pairPoll(w http.ResponseWriter, r *http.Request) {
	var req struct {
		DeviceCode string `json:"device_code"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	ip := info(r).IP
	if limited(w, s.PairLimiter, pairKey("poll", ip), "unknown pairing codes") {
		return
	}
	var token string
	var sess auth.Session
	status, err := s.Pairings.Poll(clip(req.DeviceCode, 64), func(p invites.Pairing) error {
		d, err := s.Invites.Get(r.Context(), p.TokenID)
		if err != nil {
			return err
		}
		if d.State != "active" {
			// Revoked between approval and the TV's poll.
			return invites.ErrPairingNotFound
		}
		token, sess, err = s.Auth.SignInDevice(r.Context(), d.UserID, d.ID, d.Scope.ExpiresAt, p.Device, ip)
		return err
	})
	switch {
	case errors.Is(err, invites.ErrPairingNotFound):
		s.PairLimiter.Fail(pairKey("poll", ip))
		writeError(w, http.StatusNotFound, "pairing_not_found", "This pairing code has expired or was turned down. Start again for a new code.")
	case err != nil:
		s.internal(w, r, err)
	case status == invites.Pending:
		writeJSON(w, http.StatusOK, map[string]any{"status": status, "interval": int(invites.PollInterval.Seconds())})
	default:
		s.Log.Info("login", "user", sess.User.Username, "device_token", sess.TokenID, "ip", ip, "method", "pairing")
		writeJSON(w, http.StatusOK, map[string]any{"status": status, "token": token, "expires_at": sess.ExpiresAt, "user": toUserJSON(sess.User)})
	}
}

func (s *Server) adminDevices(w http.ResponseWriter, r *http.Request) {
	list, err := s.Invites.List(r.Context())
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"devices": list})
}

// adminMintInvite makes an invite. Its secret is in this answer and nowhere
// else: the server keeps only a hash.
func (s *Server) adminMintInvite(w http.ResponseWriter, r *http.Request) {
	var req scopeJSON
	if !readJSON(w, r, &req) {
		return
	}
	sc, err := req.scope()
	if err != nil {
		writeError(w, http.StatusBadRequest, "bad_request", err.Error())
		return
	}
	by := info(r).Session.User.Username
	d, secret, err := s.Invites.Mint(r.Context(), by, req.Name, sc)
	if err != nil {
		writeError(w, http.StatusBadRequest, "bad_request", err.Error())
		return
	}
	link := s.origin(r) + "/#/invite/" + secret
	png, err := invites.QRPNG(link)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	s.Log.Info("invite minted", "by", by, "device_token", d.ID, "name", d.Name)
	writeJSON(w, http.StatusCreated, map[string]any{"device": d, "invite": secret, "url": link,
		"qr_png": base64.StdEncoding.EncodeToString(png)})
}

func (s *Server) adminRevokeDevice(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "device_id")
	if !ok {
		return
	}
	by := info(r).Session.User.Username
	cut, err := s.revokeDevice(r.Context(), id, by)
	if errors.Is(err, invites.ErrNotFound) {
		writeError(w, http.StatusNotFound, "not_found", "No such device.")
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	d, err := s.Invites.Get(r.Context(), id)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"device": d, "streams_stopped": cut})
}

// adminCloseInviteLink stops an invite's link taking new devices. Those that
// joined with it stay signed in.
func (s *Server) adminCloseInviteLink(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "device_id")
	if !ok {
		return
	}
	d, err := s.Invites.CloseLink(r.Context(), id)
	switch {
	case errors.Is(err, invites.ErrNotFound):
		writeError(w, http.StatusNotFound, "not_found", "No such device.")
	case errors.Is(err, invites.ErrUnused):
		writeError(w, http.StatusConflict, "invite_unused", "No device has joined with this invite yet. Cancel the invite instead.")
	case err != nil:
		s.internal(w, r, err)
	default:
		s.Log.Info("invite link closed", "device_token", id, "by", info(r).Session.User.Username)
		writeJSON(w, http.StatusOK, map[string]any{"device": d})
	}
}

// revokeDevice revokes a token and cuts its open streams at once, through the
// same stream registry Activity's Stop uses. Its sessions are already gone, so
// the device's very next request is refused too.
func (s *Server) revokeDevice(ctx context.Context, id int64, by string) (int, error) {
	// A lent tape's device is the loan: revoking it (or the borrower signing
	// out) brings the tape back, rather than leaving the owner's copy held
	// by a device that can no longer play it.
	if s.Loans != nil {
		l, ok, err := s.Loans.ForToken(ctx, id)
		if err != nil {
			return 0, err
		}
		if ok && l.State == "out" {
			return s.returnLoan(ctx, l.ID, by)
		}
	}
	open, err := s.Invites.Revoke(ctx, id, by)
	if err != nil {
		return 0, err
	}
	cut := s.cutStreams(open)
	s.Log.Info("device revoked", "device_token", id, "by", by, "open_streams", cut)
	return cut, nil
}

func (s *Server) cutStreams(sessions []string) int {
	n := 0
	for _, id := range sessions {
		n += s.streams.cancel(id)
		if s.HLS != nil && s.HLS.Stop(id) {
			n++
		}
	}
	return n
}

// CutExpiredDevices stops the open streams of devices whose token has expired:
// the next request is refused anyway, and this ends a film already playing. It
// also cuts what a command (`vcrx user passwd`) ended without this server.
// The server runs it every minute.
func (s *Server) CutExpiredDevices(ctx context.Context) int {
	// Lent tapes first, so a borrower's film ends with "Be kind, rewind."
	// rather than the plain expired-invite message.
	n := 0
	playing := s.streams.sessions()
	if s.HLS != nil {
		playing = append(playing, s.HLS.Sessions()...)
	}
	for _, id := range playing {
		if _, ended := s.Playback.Terminated(ctx, id); ended {
			n += s.cutStreams([]string{id})
		}
	}
	if s.Loans != nil {
		due, err := s.Loans.SweepExpired(ctx)
		if err != nil {
			s.Log.Warn("end expired loans", "err", err)
		} else if len(due) > 0 {
			cut := s.cutStreams(due)
			n += cut
			s.Log.Info("expired loans' streams stopped", "sessions", len(due), "open_streams", cut)
		}
	}
	open, err := s.Invites.EndExpired(ctx)
	if err != nil {
		s.Log.Warn("end expired devices' streams", "err", err)
		return n
	}
	if len(open) > 0 {
		cut := s.cutStreams(open)
		n += cut
		s.Log.Info("expired devices' streams stopped", "sessions", len(open), "open_streams", cut)
	}
	return n + s.cutEndedSignIns(ctx)
}

// cutEndedSignIns stops what is still being sent to a sign-in that is gone
// before its time, so ended on purpose. One that ran out by its age is left to
// play to its end.
func (s *Server) cutEndedSignIns(ctx context.Context) int {
	n := 0
	for key, expires := range s.streams.senders() {
		sess, err := s.Auth.ByKey(ctx, key)
		switch {
		case err == nil:
			s.streams.seen(sess)
		case errors.Is(err, auth.ErrInvalidToken) && expires > time.Now().UnixMilli():
			n += s.streams.cancelSignIn(key)
		}
	}
	return n
}

// streamOnly keeps invited devices to streaming (milestone 9's no-copy line):
// they reach a file only inside one of their own open playback sessions for
// it, never outside one. Inside a session the file is served as the player
// asks (ranges or whole), so this bounds files to scope, playback and
// revocation; it is not copy protection. plays says whether a session plays the
// file asked for (a version, an extra such as a trailer, a music track or an
// audiobook's file). Accounts and
// profiles are the household's own devices, which may download.
func (s *Server) streamOnly(w http.ResponseWriter, r *http.Request, session string, plays func(playback.StreamSession) bool) bool {
	sess := info(r).Session
	if sess.TokenID == 0 {
		return true
	}
	if session != "" {
		ss, err := s.Playback.ForFile(r.Context(), sess.User.ID, session)
		if err == nil && plays(ss) && !ss.Ended {
			return true
		}
		if err != nil && !errors.Is(err, playback.ErrSessionNotFound) {
			s.internal(w, r, err)
			return false
		}
	}
	writeError(w, http.StatusForbidden, "stream_only", "An invited device can play this, but not download it. Start it from the player.")
	return false
}

type pairingJSON struct {
	UserCode  string  `json:"user_code"`
	Name      *string `json:"device_name"`
	Model     *string `json:"device_model"`
	Platform  *string `json:"platform"`
	Client    *string `json:"client"`
	IP        string  `json:"ip"`
	Location  string  `json:"location"`
	CreatedAt int64   `json:"created_at"`
	ExpiresAt int64   `json:"expires_at"`
}

func opt(s string) *string {
	if s == "" {
		return nil
	}
	return &s
}

// pairingFor finds a waiting pairing for an admin. Wrong codes count against
// the admin's address, so a code cannot be found by trying them all.
func (s *Server) pairingFor(w http.ResponseWriter, r *http.Request) (string, bool) {
	ip := info(r).IP
	if limited(w, s.PairLimiter, pairKey("code", ip), "wrong pairing codes") {
		return "", false
	}
	code := invites.NormalizeCode(clip(r.PathValue("code"), 32))
	if _, err := s.Pairings.Lookup(code); err != nil {
		s.PairLimiter.Fail(pairKey("code", ip))
		writeError(w, http.StatusNotFound, "pairing_not_found", "No TV is waiting with that code. Codes last ten minutes and work once.")
		return "", false
	}
	return code, true
}

func (s *Server) adminPairing(w http.ResponseWriter, r *http.Request) {
	code, ok := s.pairingFor(w, r)
	if !ok {
		return
	}
	p, err := s.Pairings.Lookup(code)
	if err != nil {
		writeError(w, http.StatusNotFound, "pairing_not_found", "No TV is waiting with that code.")
		return
	}
	writeJSON(w, http.StatusOK, pairingJSON{UserCode: invites.FormatCode(p.UserCode), Name: opt(p.Device.Name), Model: opt(p.Device.Model),
		Platform: opt(p.Device.Platform), Client: opt(p.Device.Client), IP: p.IP, Location: activity.Location(p.IP),
		CreatedAt: p.CreatedAt.UnixMilli(), ExpiresAt: p.ExpiresAt.UnixMilli()})
}

func (s *Server) adminApprovePairing(w http.ResponseWriter, r *http.Request) {
	var req scopeJSON
	if !readJSON(w, r, &req) {
		return
	}
	code, ok := s.pairingFor(w, r)
	if !ok {
		return
	}
	sc, err := req.scope()
	if err != nil {
		writeError(w, http.StatusBadRequest, "bad_request", err.Error())
		return
	}
	by := info(r).Session.User.Username
	var d invites.Device
	err = s.Pairings.Approve(code, func(p invites.Pairing) (int64, error) {
		name := req.Name
		if strings.TrimSpace(name) == "" {
			name = p.Device.Name
		}
		var err error
		d, err = s.Invites.Approve(r.Context(), by, name, sc, p.Device)
		return d.ID, err
	})
	switch {
	case errors.Is(err, invites.ErrPairingNotFound):
		writeError(w, http.StatusNotFound, "pairing_not_found", "No TV is waiting with that code.")
	case err != nil:
		writeError(w, http.StatusBadRequest, "bad_request", err.Error())
	default:
		s.Log.Info("pairing approved", "by", by, "device_token", d.ID, "name", d.Name)
		writeJSON(w, http.StatusCreated, map[string]any{"device": d})
	}
}

func (s *Server) adminDenyPairing(w http.ResponseWriter, r *http.Request) {
	code, ok := s.pairingFor(w, r)
	if !ok {
		return
	}
	if err := s.Pairings.Deny(code); err != nil {
		writeError(w, http.StatusNotFound, "pairing_not_found", "No TV is waiting with that code.")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
