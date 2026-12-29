package api

import (
	"context"
	"net/http"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/federation"
	"github.com/pete-builds/vcrx-media-server/server/internal/playback"
)

// Each person's place in a friend's title is kept on this server. On the
// friend's server this whole household is one user, and its place there would
// show one person where another stopped.

// placeWatch is what a session on a peer has said so far, for the place.
type placeWatch struct {
	titleHash  string // empty when the peer did not say what the title is
	durationMs *int64
	at         int64
	playing    bool // something was watched, or opening and closing it is no place
	over       bool // it said stop or error: what comes later is no place
}

// peerPlace is where the caller goes on in a title they have been allowed to
// see, and the length of its longest copy. A place past the end of every copy
// there is now is none.
func (s *Server) peerPlace(ctx context.Context, userID, peerID int64, d federation.Detail) (int64, *int64, error) {
	at, err := s.Peers.Place(ctx, federation.PlaceOf{UserID: userID, PeerID: peerID, ItemID: d.ID, TitleHash: d.Hash()})
	var longest *int64
	for _, v := range d.Versions {
		if v.DurationMs != nil && (longest == nil || *v.DurationMs > *longest) {
			longest = v.DurationMs
		}
	}
	if federation.Over(at, longest) {
		at = 0
	}
	return at, longest, err
}

// watched takes one event of ps, and answers the place to keep, and the film's
// length, if there is a new one. As for this server's own titles, the player's
// length goes before the listed one, and the first stop or error is the last word. A session that has not moved has watched nothing new: a paused
// device closed later does not bring back a place since passed elsewhere.
func (t *peerSessionTable) watched(ps *peerSession, ev playback.Event) (at int64, durationMs *int64, ok bool) {
	t.mu.Lock()
	defer t.mu.Unlock()
	w := &ps.place
	if w.titleHash == "" || w.over {
		return 0, nil, false
	}
	w.over = ev.Type == "stop" || ev.Type == "error"
	if ev.DurationMs != nil && *ev.DurationMs > 0 {
		length := withinFilm(*ev.DurationMs, nil)
		w.durationMs = &length
	}
	switch ev.Type {
	case "start", "resume", "progress", "pause":
		w.playing = true
	case "seek", "stop":
	default:
		return 0, nil, false
	}
	at = withinFilm(ev.PositionMs, w.durationMs)
	if !w.playing || max(at-w.at, w.at-at) < playback.SamePositionMs {
		return 0, nil, false
	}
	w.at = at
	return at, w.durationMs, true
}

// keepPeerPlace saves the caller's place from an event. A film goes on without it.
func (s *Server) keepPeerPlace(r *http.Request, ps *peerSession, ev playback.Event) {
	at, durationMs, ok := s.peerSessions.watched(ps, ev)
	if !ok {
		return
	}
	of := federation.PlaceOf{UserID: ps.UserID, PeerID: ps.PeerID, ItemID: ps.ItemID, TitleHash: ps.place.titleHash}
	// A stop is often the last thing an app says before it is gone.
	ctx, cancel := context.WithTimeout(context.WithoutCancel(r.Context()), 5*time.Second)
	defer cancel()
	if err := s.Peers.SavePlace(ctx, of, at, durationMs); err != nil {
		s.Log.Warn("keep the place in a friend's title", "peer", ps.PeerID, "item", ps.ItemID, "err", err)
	}
}
