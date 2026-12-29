package api

import (
	"database/sql"
	"encoding/base64"
	"errors"
	"net/http"
	"strconv"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/invites"
	"github.com/pete-builds/vcrx-media-server/server/internal/remote"
)

// The phone remote, the TV's side. A TV can be controlled only while it holds
// its event stream open, and only by what it paired with, so a TV with remote
// control turned off simply does not open it.

func tooManyCodes(w http.ResponseWriter, wait time.Duration) {
	w.Header().Set("Retry-After", strconv.Itoa(int(wait.Seconds())+1))
	writeError(w, http.StatusTooManyRequests, "rate_limited",
		"Too many pairing codes from this address. Try again in "+strconv.Itoa(int(wait.Minutes())+1)+" minutes.")
}

// tvCode makes the code a TV shows. The QR code carries it in the fragment of
// the web app's address, the part of a URL a browser never sends, so it stays
// out of this server's logs and any proxy's.
func (s *Server) tvCode(w http.ResponseWriter, r *http.Request) {
	ri := info(r)
	attempt, ok, wait := s.PairLimiter.Take(pairKey("remote-code", ri.IP))
	if !ok {
		tooManyCodes(w, wait)
		return
	}
	attempt.Failed() // every code counts
	code, err := s.RemoteCodes.New(remote.TVIdentity{Session: ri.Session.Key, UserID: ri.Session.User.ID})
	if err != nil {
		s.internal(w, r, err)
		return
	}
	link := s.origin(r) + "/#/remote/pair/" + code
	png, err := invites.QRPNG(link)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"code": invites.FormatCode(code), "url": link,
		"qr_png": base64.StdEncoding.EncodeToString(png), "expires_in": int(remote.CodeTTL.Seconds())})
}

func (s *Server) tvDropCode(w http.ResponseWriter, r *http.Request) {
	s.RemoteCodes.Drop(info(r).Session.Key)
	w.WriteHeader(http.StatusNoContent)
}

// tvOff is a TV turning remote control off: at once, without waiting for a
// proxy to notice that its stream closed. The same sign-in may be controlling
// another TV, and that goes on.
func (s *Server) tvOff(w http.ResponseWriter, r *http.Request) {
	me := info(r).Session.Key
	s.RemoteCodes.Drop(me)
	s.RemoteHub.DropTV(me)
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) tvState(w http.ResponseWriter, r *http.Request) {
	var st remote.State
	if !readJSON(w, r, &st) {
		return
	}
	if err := st.Validate(); err != nil {
		writeError(w, http.StatusBadRequest, "bad_request", err.Error())
		return
	}
	ri := info(r)
	var item sql.NullInt64
	if pb := st.Playback; pb != nil && pb.SessionID != "" {
		// Only a session of this very sign-in counts, so a TV cannot name
		// someone else's.
		err := s.DB.QueryRowContext(r.Context(), `SELECT item_id FROM playback_sessions WHERE id = ? AND auth_session_id = ?`,
			pb.SessionID, ri.Session.ID).Scan(&item)
		if err != nil && !errors.Is(err, sql.ErrNoRows) {
			s.internal(w, r, err)
			return
		}
	}
	if err := s.RemoteHub.Report(ri.Session.Key, st, item.Int64); err != nil {
		writeError(w, http.StatusConflict, "not_connected", "Open the event stream first, and report with the connection it gave.")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) tvResult(w http.ResponseWriter, r *http.Request) {
	var req struct {
		ID string `json:"id"`
		OK bool   `json:"ok"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	s.RemoteHub.Answered(info(r).Session.Key, req.ID, remote.Answer{OK: req.OK})
	w.WriteHeader(http.StatusNoContent)
}

type remotePhoneJSON struct {
	ID       int64  `json:"id"`
	Name     string `json:"name"`
	User     string `json:"user"`
	PairedAt int64  `json:"paired_at"`
}

func (s *Server) phonesOf(r *http.Request) ([]remotePhoneJSON, error) {
	ps, err := s.Remotes.ForTV(r.Context(), info(r).Session.Key)
	if err != nil {
		return nil, err
	}
	out := make([]remotePhoneJSON, 0, len(ps))
	for _, p := range ps {
		out = append(out, remotePhoneJSON{ID: p.ID, Name: deviceName(p.Controller), User: p.Controller.UserName, PairedAt: p.CreatedAt})
	}
	return out, nil
}

func (s *Server) tvRemovePhone(w http.ResponseWriter, r *http.Request) {
	me := info(r).Session.Key
	s.removePairing(w, r, "removed on the TV", func(p remote.Pairing) bool { return p.TV.Session == me })
}
