package api

import (
	"context"
	"errors"
	"net/http"
	"slices"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/catalog"
	"github.com/pete-builds/vcrx-media-server/server/internal/remote"
)

// The phone remote, the controller's side: a phone or browser pairs with the
// code a TV shows, sees what its TVs are doing and sends them commands. The
// TV's side is remote_tv.go, who may control whom remote_access.go, and
// docs/REMOTE-CONTROL.md is the protocol.
//
// Every route here is for accounts and household profiles. Being signed in to
// the same account as a TV gives no control of it: only a pairing does.

const tvStatePath = "/api/v1/remote/tv/state"

// openTimeout is how long a TV has to start a title it was sent.
const openTimeout = 20 * time.Second

// stopTimeout is how long a transfer waits for the first TV to say that it has
// stopped. With openTimeout it stays under what the apps wait for an answer.
const stopTimeout = 3 * time.Second

func (s *Server) remoteRoutes() []route {
	return []route{
		{"POST", "/api/v1/remote/pair", accounts, s.remotePair},
		{"GET", "/api/v1/remote/devices", accounts, s.remoteDevices},
		{"GET", "/api/v1/remote/events", accounts, s.remoteEvents},
		{"DELETE", "/api/v1/remote/devices/{pairing_id}", accounts, s.remoteUnpair},
		{"POST", "/api/v1/remote/devices/{pairing_id}/commands", accounts, s.remoteCommand},
		{"POST", "/api/v1/remote/devices/{pairing_id}/transfer", accounts, s.remoteTransfer},
		{"GET", "/api/v1/remote/tv/events", accounts, s.tvEvents},
		{"PUT", tvStatePath, accounts, s.tvState},
		{"POST", "/api/v1/remote/tv/results", accounts, s.tvResult},
		{"POST", "/api/v1/remote/tv/code", accounts, s.tvCode},
		{"DELETE", "/api/v1/remote/tv/code", accounts, s.tvDropCode},
		{"DELETE", "/api/v1/remote/tv/phones/{pairing_id}", accounts, s.tvRemovePhone},
		{"DELETE", "/api/v1/remote/tv", accounts, s.tvOff},
		{"GET", "/api/v1/admin/remotes", adminOnly, s.adminRemotes},
		{"DELETE", "/api/v1/admin/remotes/{pairing_id}", adminOnly, s.adminRemoveRemote},
	}
}

func (s *Server) remotePair(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Code string `json:"code"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	ri := info(r)
	// Counted before the code is looked at, so guesses sent at once cannot
	// all pass the check.
	attempt, ok, wait := s.PairLimiter.Take(pairKey("remote", ri.IP))
	if !ok {
		tooManyCodes(w, wait)
		return
	}
	tv, err := s.RemoteCodes.Look(clip(req.Code, 32))
	if errors.Is(err, remote.ErrBadCode) {
		attempt.Failed()
		noSuchCode(w)
		return
	}
	// A refusal counts as a wrong code does: the code still works, so nothing else
	// would end the tries.
	if tv.Session == ri.Session.Key {
		attempt.Failed()
		writeError(w, http.StatusBadRequest, "same_device", "Enter this code on your phone, not on the TV.")
		return
	}
	can, err := s.reachOf(r.Context(), ri.Session.User.ID, tv.UserID)
	if err != nil {
		attempt.Refund()
		s.internal(w, r, err)
		return
	}
	if can == noReach {
		attempt.Failed()
		writeError(w, http.StatusForbidden, "profile_not_allowed", "This profile can only control a TV that is using the same profile.")
		return
	}
	attempt.Refund()
	// Spent only now, and in one step: of two phones with the same code, one pairs.
	if _, err := s.RemoteCodes.Use(clip(req.Code, 32)); err != nil {
		noSuchCode(w)
		return
	}
	p, err := s.Remotes.Pair(r.Context(), tv, ri.Session)
	switch {
	case errors.Is(err, remote.ErrNotPaired):
		writeError(w, http.StatusNotFound, "code_not_found", "That TV has signed out or switched profile. Get a new code on the TV.")
		return
	case errors.Is(err, remote.ErrTooManyPairings):
		writeError(w, http.StatusConflict, "too_many_pairings", "Too many devices are paired. Remove one first.")
		return
	case err != nil:
		s.internal(w, r, err)
		return
	}
	s.RemoteHub.PairingsChanged(p.TV.Session, p.Controller.Session)
	s.Log.Info("remote paired", "pairing", p.ID, "tv", p.TV.Device, "controller", p.Controller.Device, "user", ri.Session.User.Username)
	d, err := s.remoteDevice(r.Context(), ri, remoteTV{p, can})
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusCreated, map[string]any{"device": d})
}

func noSuchCode(w http.ResponseWriter) {
	writeError(w, http.StatusNotFound, "code_not_found", "No TV is showing that code. Codes last five minutes and work once.")
}

// remoteDeviceJSON is a TV as one controller may see it.
type remoteDeviceJSON struct {
	ID       int64  `json:"id"`
	Name     string `json:"name"`
	Profile  string `json:"profile"`
	PairedAt int64  `json:"paired_at"`
	Online   bool   `json:"online"`
	// Can lists the commands the TV takes from this controller now.
	Can      []string            `json:"can"`
	Volume   *remote.Level       `json:"volume"`
	Playback *remotePlaybackJSON `json:"playback"`
}

type remotePlaybackJSON struct {
	ID    string `json:"id"`
	State string `json:"state"`
	// Item is null when the TV plays something this controller may not see,
	// or something that is not a movie or an episode of this server. The two
	// look the same, and everything below is then empty.
	Item       *catalog.ItemSummary `json:"item"`
	PositionMs *int64               `json:"position_ms"`
	PositionAt *int64               `json:"position_at"`
	DurationMs *int64               `json:"duration_ms"`
	Audio      []remote.Track       `json:"audio"`
	Subtitles  []remote.Track       `json:"subtitles"`
	Skip       string               `json:"skip"`
	JustThis   bool                 `json:"just_this"`
}

func deviceName(e remote.End) string {
	if e.Device != "" {
		return e.Device
	}
	return "Unnamed device"
}

func (s *Server) remoteDevice(ctx context.Context, ri *reqInfo, p remoteTV) (remoteDeviceJSON, error) {
	d := remoteDeviceJSON{ID: p.ID, Name: deviceName(p.TV), Profile: p.TV.UserName, PairedAt: p.CreatedAt, Can: []string{}}
	rep, online := s.RemoteHub.Last(p.TV.Session)
	if !online {
		return d, nil
	}
	d.Online, d.Can, d.Volume = true, rep.Can, rep.Volume
	if p.reach != fullReach {
		d.Can = remote.NoBrowsing(d.Can)
	}
	pb := rep.Playback
	if pb == nil {
		return d, nil
	}
	d.Playback = &remotePlaybackJSON{ID: pb.ID, State: pb.State, Audio: []remote.Track{}, Subtitles: []remote.Track{}}
	item, err := s.visibleItem(ctx, ri, rep.ItemID)
	if err != nil {
		return d, err
	}
	if item == nil {
		d.Can = remote.Blind(d.Can)
		return d, nil
	}
	at := rep.At.UnixMilli()
	d.Playback.Item, d.Playback.PositionMs, d.Playback.PositionAt, d.Playback.DurationMs = item, &pb.PositionMs, &at, &pb.DurationMs
	d.Playback.Skip, d.Playback.JustThis = pb.Skip, pb.JustThis
	d.Playback.Audio = append(d.Playback.Audio, pb.Audio...)
	d.Playback.Subtitles = append(d.Playback.Subtitles, pb.Subtitles...)
	return d, nil
}

type remoteDevicesJSON struct {
	// Now is the server's clock, which expires_at and position_at go by.
	Now     int64              `json:"now"`
	Devices []remoteDeviceJSON `json:"devices"`
}

func (s *Server) remoteSnapshot(ctx context.Context, ri *reqInfo, ps []remoteTV) (remoteDevicesJSON, error) {
	out := remoteDevicesJSON{Now: time.Now().UnixMilli(), Devices: make([]remoteDeviceJSON, 0, len(ps))}
	for _, p := range ps {
		d, err := s.remoteDevice(ctx, ri, p)
		if err != nil {
			return out, err
		}
		out.Devices = append(out.Devices, d)
	}
	return out, nil
}

func (s *Server) remoteDevices(w http.ResponseWriter, r *http.Request) {
	ri := info(r)
	ps, err := s.remotesOf(r.Context(), ri.Session.Key)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	out, err := s.remoteSnapshot(r.Context(), ri, ps)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, out)
}

func (s *Server) remoteUnpair(w http.ResponseWriter, r *http.Request) {
	me := info(r).Session.Key
	s.removePairing(w, r, "removed by the controller", func(p remote.Pairing) bool { return p.Controller.Session == me })
}

// remoteErr answers for a command the hub or the TV turned down. None of the
// answers names a title.
func (s *Server) remoteErr(w http.ResponseWriter, r *http.Request, err error) {
	for _, x := range []struct {
		is        error
		status    int
		code, msg string
	}{
		{remote.ErrOffline, 409, "tv_offline", "That TV is not connected. Open VCRX on it."},
		{remote.ErrExpired, 409, "command_expired", "That took too long to reach the server. Try again."},
		{remote.ErrDuplicate, 409, "duplicate_command", "That command was already sent."},
		{remote.ErrPlaybackEnded, 409, "playback_ended", "The TV is no longer playing that."},
		{remote.ErrUnsupported, 409, "not_supported", "The TV cannot do that right now."},
		{remote.ErrBusy, 503, "tv_busy", "The TV is not keeping up. Try again."},
		{remote.ErrTooFast, 429, "slow_down", "Too many commands at once."},
		{remote.ErrNoAnswer, 504, "no_answer", "The TV did not start it in time."},
	} {
		if errors.Is(err, x.is) {
			writeError(w, x.status, x.code, x.msg)
			return
		}
	}
	s.internal(w, r, err)
}

// open sends a title to a TV and waits until it plays. It writes the refusal
// when it does not.
func (s *Server) open(ctx context.Context, w http.ResponseWriter, r *http.Request, tv auth.SessionKey, c remote.Command) bool {
	ctx, cancel := context.WithTimeout(ctx, openTimeout)
	defer cancel()
	a, err := s.RemoteHub.Ask(ctx, info(r).Session.Key, tv, c)
	switch {
	case err != nil:
		s.remoteErr(w, r, err)
	case !a.OK:
		writeError(w, http.StatusConflict, "tv_failed", "The TV could not play it.")
	default:
		return true
	}
	return false
}

func (s *Server) remoteCommand(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "pairing_id")
	if !ok {
		return
	}
	var c remote.Command
	if !readJSON(w, r, &c) {
		return
	}
	if err := c.Validate(); err != nil {
		writeError(w, http.StatusBadRequest, "bad_request", err.Error())
		return
	}
	p, ok := s.pairingOf(w, r, id)
	if !ok {
		return
	}
	c.Pairing = p.ID
	ri := info(r)
	if c.Type == remote.Open {
		if s.openable(w, r, p.TV, c.ItemID) && s.open(r.Context(), w, r, p.TV.Session, c) {
			w.WriteHeader(http.StatusNoContent)
		}
		return
	}
	if p.reach != fullReach && remote.Browses(c.Type) {
		writeError(w, http.StatusForbidden, "no_browsing", "That TV shows more than this profile may see, so you can only play and pause here.")
		return
	}
	blind := false
	if remote.OnPlayback(c.Type) {
		rep, _ := s.RemoteHub.Last(p.TV.Session)
		item, err := s.visibleItem(r.Context(), ri, rep.ItemID)
		if err != nil {
			s.internal(w, r, err)
			return
		}
		blind = item == nil
	}
	if err := s.RemoteHub.Send(ri.Session.Key, p.TV.Session, c, blind); err != nil {
		s.remoteErr(w, r, err)
		return
	}
	w.WriteHeader(http.StatusAccepted)
}

// remoteTransfer moves what one TV plays to another: the second starts where
// the first is, and only then does the first stop. If the second does not
// start, the first is left alone.
func (s *Server) remoteTransfer(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "pairing_id")
	if !ok {
		return
	}
	var req struct {
		ID         string `json:"id"`
		ExpiresAt  int64  `json:"expires_at"`
		PlaybackID string `json:"playback_id"`
		To         int64  `json:"to"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	from, ok := s.pairingOf(w, r, id)
	if !ok {
		return
	}
	to, ok := s.pairingOf(w, r, req.To)
	if !ok {
		return
	}
	if from.ID == to.ID {
		writeError(w, http.StatusBadRequest, "bad_request", "Choose another TV.")
		return
	}
	rep, online := s.RemoteHub.Last(from.TV.Session)
	switch {
	case !online:
		s.remoteErr(w, r, remote.ErrOffline)
		return
	case rep.Playback == nil || rep.Playback.ID != req.PlaybackID:
		s.remoteErr(w, r, remote.ErrPlaybackEnded)
		return
	case !slices.Contains(rep.Can, remote.Stop):
		// It would play on beside the other.
		s.remoteErr(w, r, remote.ErrUnsupported)
		return
	}
	if !s.openable(w, r, to.TV, rep.ItemID) {
		return
	}
	pos := rep.PositionAt(time.Now())
	c := remote.Command{ID: req.ID, Type: remote.Open, ExpiresAt: req.ExpiresAt, ItemID: rep.ItemID, PositionMs: &pos, JustThis: rep.Playback.JustThis, Pairing: to.ID}
	if err := c.Validate(); err != nil {
		writeError(w, http.StatusBadRequest, "bad_request", err.Error())
		return
	}
	// The phone may go to sleep half way: the move is finished regardless.
	r = r.WithContext(context.WithoutCancel(r.Context()))
	if !s.open(r.Context(), w, r, to.TV.Session, c) {
		return
	}
	stop := remote.Command{ID: req.ID + ":stop", Type: remote.Stop, PlaybackID: req.PlaybackID,
		ExpiresAt: time.Now().Add(remote.MaxCommandAge / 2).UnixMilli(), Pairing: from.ID}
	writeJSON(w, http.StatusOK, map[string]any{"position_ms": pos, "source_stopped": s.stopSource(r, from, stop)})
}

// stopSource stops the TV a playback was moved from, and reports whether that
// TV has said that it no longer plays it. Starting the other took a while, and
// this one may have removed the phone meanwhile.
func (s *Server) stopSource(r *http.Request, from remoteTV, stop remote.Command) bool {
	if !s.stillPaired(r, from) {
		return false
	}
	err := s.RemoteHub.Send(info(r).Session.Key, from.TV.Session, stop, true)
	if err != nil && !errors.Is(err, remote.ErrPlaybackEnded) {
		return false
	}
	for late := time.Now().Add(stopTimeout); ; time.Sleep(50 * time.Millisecond) {
		// A TV that went away may be playing on, so silence is not a stop.
		rep, online := s.RemoteHub.Last(from.TV.Session)
		if online && (rep.Playback == nil || rep.Playback.ID != stop.PlaybackID) {
			return true
		}
		if time.Now().After(late) {
			return false
		}
	}
}

// Admin: every pairing on the server.

func (s *Server) adminRemotes(w http.ResponseWriter, r *http.Request) {
	ps, err := s.Remotes.All(r.Context())
	if err != nil {
		s.internal(w, r, err)
		return
	}
	type row struct {
		ID             int64  `json:"id"`
		PairedAt       int64  `json:"paired_at"`
		TV             string `json:"tv"`
		TVUser         string `json:"tv_user"`
		TVOnline       bool   `json:"tv_online"`
		Controller     string `json:"controller"`
		ControllerUser string `json:"controller_user"`
	}
	out := make([]row, 0, len(ps))
	for _, p := range ps {
		_, online := s.RemoteHub.Last(p.TV.Session)
		out = append(out, row{p.ID, p.CreatedAt, deviceName(p.TV), p.TV.UserName, online, deviceName(p.Controller), p.Controller.UserName})
	}
	writeJSON(w, http.StatusOK, map[string]any{"remotes": out})
}

func (s *Server) adminRemoveRemote(w http.ResponseWriter, r *http.Request) {
	s.removePairing(w, r, "removed by an admin", func(remote.Pairing) bool { return true })
}

// removePairing ends the pairing in the path when mine says the caller may.
func (s *Server) removePairing(w http.ResponseWriter, r *http.Request, why string, mine func(remote.Pairing) bool) {
	id, ok := pathID(w, r, "pairing_id")
	if !ok {
		return
	}
	p, err := s.Remotes.Get(r.Context(), id)
	if errors.Is(err, remote.ErrNotPaired) || (err == nil && !mine(p)) {
		writeError(w, http.StatusNotFound, "not_paired", "No such pairing.")
		return
	}
	if err == nil {
		err = s.endPairing(r.Context(), p, why)
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
