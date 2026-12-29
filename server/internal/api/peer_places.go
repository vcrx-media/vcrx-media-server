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
	newLength  bool // durationMs has changed, and at has not been held against it yet
	at         int64
	playing    bool // something was watched, or opening and closing it is no place
	over       bool // it said stop or error: what comes later is no place
}

// peerPlace is where the caller goes on in a title they have been allowed to
// see, the place as it was saved, and the length of the title's longest copy. A
// place past the end of every copy there is now is none.
func (s *Server) peerPlace(ctx context.Context, userID, peerID int64, d federation.Detail) (at, saved int64, longest *int64, err error) {
	saved, err = s.Peers.Place(ctx, federation.PlaceOf{UserID: userID, PeerID: peerID, ItemID: d.ID, TitleHash: d.Hash()})
	for _, v := range d.Versions {
		if v.DurationMs != nil && (longest == nil || *v.DurationMs > *longest) {
			longest = v.DurationMs
		}
	}
	if !federation.Over(saved, longest) {
		at = saved
	}
	return at, saved, longest, err
}

// placeNews is what an event says about the place: to keep at, or, when finished,
// that the film is over at the place this session had before.
type placeNews struct {
	at         int64
	durationMs *int64
	finished   bool
}

// watched takes one event of ps, and answers what is new about the place, if
// anything. As for this server's own titles, the player's length goes before the
// listed one, and the first stop or error is the last word. A session that has not
// moved has watched nothing new: a paused device closed later does not bring back
// a place since passed elsewhere. It may only learn the film's length by then,
// and with it that the film was over.
func (t *peerSessionTable) watched(ps *peerSession, ev playback.Event) (placeNews, bool) {
	t.mu.Lock()
	defer t.mu.Unlock()
	w := &ps.place
	if w.titleHash == "" || w.over || !playback.KnownEvent(ev.Type) {
		return placeNews{}, false
	}
	w.over = ev.Type == "stop" || ev.Type == "error"
	if ev.DurationMs != nil && *ev.DurationMs > 0 {
		length := withinFilm(*ev.DurationMs, nil)
		w.newLength = w.newLength || w.durationMs == nil || *w.durationMs != length
		w.durationMs = &length
	}
	switch ev.Type {
	case "start", "resume", "progress", "pause":
		w.playing = true
	case "seek", "stop":
	default:
		return placeNews{}, false
	}
	if !w.playing {
		return placeNews{}, false
	}
	newLength := w.newLength
	w.newLength = false
	// Both held to the same length: a film that gets shorter does not move anyone.
	at, was := withinFilm(ev.PositionMs, w.durationMs), withinFilm(w.at, w.durationMs)
	if max(at-was, was-at) < playback.SamePositionMs {
		return placeNews{at: w.at, finished: true}, newLength && federation.Over(at, w.durationMs)
	}
	w.at = at
	return placeNews{at: at, durationMs: w.durationMs}, true
}

// keepPeerPlace saves the caller's place from an event. A film goes on without it.
func (s *Server) keepPeerPlace(r *http.Request, ps *peerSession, ev playback.Event) {
	news, ok := s.peerSessions.watched(ps, ev)
	if !ok {
		return
	}
	of := federation.PlaceOf{UserID: ps.UserID, PeerID: ps.PeerID, ItemID: ps.ItemID, TitleHash: ps.place.titleHash}
	// A stop is often the last thing an app says before it is gone.
	ctx, cancel := context.WithTimeout(context.WithoutCancel(r.Context()), 5*time.Second)
	defer cancel()
	var err error
	if news.finished {
		err = s.Peers.FinishPlace(ctx, of, news.at)
	} else {
		err = s.Peers.SavePlace(ctx, of, news.at, news.durationMs)
	}
	if err != nil {
		s.Log.Warn("keep the place in a friend's title", "peer", ps.PeerID, "item", ps.ItemID, "err", err)
	}
}
