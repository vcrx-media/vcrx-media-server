package api

import (
	"context"
	"errors"
	"net/http"
	"slices"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/catalog"
	"github.com/pete-builds/vcrx-media-server/server/internal/household"
	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
	"github.com/pete-builds/vcrx-media-server/server/internal/remote"
)

// Who may control whose TV, and what a controller may be told about it.

// reach is how much of a TV a controller has.
type reach int

const (
	noReach reach = iota
	// playOnly is transport, volume and titles it may see itself. The TV shows
	// more than the controller may see, so it cannot look around on it.
	playOnly
	fullReach
)

// reachOf decides what a controller signed in as one user may do with a TV
// signed in as another, however they came to be paired. A kid's profile, or
// one with a rating cap or label rules, controls only its own: through an
// adult's TV it would reach everything the adult may watch. It is asked again
// on every command, so an account made a kid's loses its TVs at once.
func (s *Server) reachOf(ctx context.Context, controller, tv int64) (reach, error) {
	if controller == tv {
		return fullReach, nil
	}
	c, err := s.Household.Get(ctx, controller)
	if errors.Is(err, household.ErrNotFound) || (err == nil && c.Kid) {
		return noReach, nil
	}
	if err != nil {
		return noReach, err
	}
	mine, err := policy.Load(ctx, s.DB, c.ID, c.IsAdmin)
	if err != nil {
		return noReach, err
	}
	if !unrestricted(mine) || (!mine.IsAdmin && len(mine.DenyLabels) > 0) {
		return noReach, nil
	}
	t, err := s.Household.Get(ctx, tv)
	if errors.Is(err, household.ErrNotFound) {
		return noReach, nil
	}
	if err != nil {
		return noReach, err
	}
	theirs, err := policy.Load(ctx, s.DB, t.ID, t.IsAdmin)
	if err != nil {
		return noReach, err
	}
	// Friends' servers are the household's only.
	if (t.Household && !c.Household) || !seesAllOf(mine, theirs) {
		return playOnly, nil
	}
	return fullReach, nil
}

// seesAllOf reports whether everything the TV app shows under one policy may
// also be seen under another, whose rating cap and labels reachOf has ruled
// out. A new permission to see something belongs here. Podcasts, the Live Music
// Archive and other servers on the home network are open to every account
// without such a cap, and music and audiobooks go by library.
func seesAllOf(mine, theirs policy.Policy) bool {
	if mine.IsAdmin {
		return true
	}
	if theirs.IsAdmin { // every library, and Activity: what everyone watches
		return false
	}
	if theirs.CanWatchLive() && !mine.CanWatchLive() {
		return false
	}
	for _, id := range theirs.LibraryIDs {
		if !mine.CanSeeLibrary(id) {
			return false
		}
	}
	return mine.MaxResolution == "" || (theirs.MaxResolution != "" &&
		policy.ResolutionRank(mine.MaxResolution) >= policy.ResolutionRank(theirs.MaxResolution))
}

// covers decides whether a pairing survives its TV switching to another
// profile: when the controller is that person, or could switch to that
// profile itself with nothing to enter. So a profile with a PIN is covered
// only for its owner's own phone, and an admin's never for a non-admin's.
func (s *Server) covers(ctx context.Context, controller int64, tv auth.User) (bool, error) {
	if can, err := s.reachOf(ctx, controller, tv.ID); err != nil || can == noReach || controller == tv.ID {
		return can != noReach, err
	}
	c, err := s.Household.Get(ctx, controller)
	if err != nil {
		return false, err
	}
	t, err := s.Household.Get(ctx, tv.ID)
	if err != nil {
		return false, err
	}
	return c.Household && t.Household && household.Needs(&c, t) == nil, nil
}

// carryRemotes moves the pairings of a TV that switched profile to its new
// session, those that cover the new profile. The rest go with the old session.
func (s *Server) carryRemotes(ctx context.Context, old auth.SessionKey, to auth.Session) {
	if s.Remotes == nil {
		return
	}
	ps, err := s.Remotes.ForTV(ctx, old)
	if err != nil {
		s.Log.Warn("profile switch: paired phones not carried over", "err", err)
		return
	}
	for _, p := range ps {
		ok, err := s.covers(ctx, p.Controller.UserID, to.User)
		if err == nil && ok {
			err = s.Remotes.Move(ctx, p.ID, remote.TVIdentity{Session: to.Key, UserID: to.User.ID})
		}
		if err != nil {
			s.Log.Warn("profile switch: a paired phone was not carried over", "pairing", p.ID, "err", err)
		}
	}
}

// dropRemote ends a session's part in remote control: its streams and its
// code. Its pairings go with its row.
func (s *Server) dropRemote(session auth.SessionKey) {
	if s.RemoteHub == nil {
		return
	}
	s.RemoteCodes.Drop(session)
	s.RemoteHub.Drop(session)
}

func (s *Server) endPairing(ctx context.Context, p remote.Pairing, why string) error {
	if err := s.Remotes.Remove(ctx, p.ID); err != nil {
		return err
	}
	s.RemoteHub.PairingsChanged(p.TV.Session, p.Controller.Session)
	s.Log.Info("remote unpaired", "pairing", p.ID, "tv", p.TV.Device, "controller", p.Controller.Device, "why", why)
	return nil
}

// remoteTV is a TV a controller may control, and how far.
type remoteTV struct {
	remote.Pairing
	reach reach
}

// remotesOf lists the TVs a controller may control now, ending any pairing
// that is no longer allowed.
func (s *Server) remotesOf(ctx context.Context, session auth.SessionKey) ([]remoteTV, error) {
	ps, err := s.Remotes.ForController(ctx, session)
	if err != nil {
		return nil, err
	}
	out := make([]remoteTV, 0, len(ps))
	for _, p := range ps {
		can, err := s.reachOf(ctx, p.Controller.UserID, p.TV.UserID)
		if err != nil {
			return nil, err
		}
		if can != noReach {
			out = append(out, remoteTV{p, can})
		} else if err := s.endPairing(ctx, p, "no longer allowed"); err != nil {
			return nil, err
		}
	}
	return out, nil
}

// pairingOf is the caller's own pairing with a TV. Anyone else's answers as if
// it did not exist.
func (s *Server) pairingOf(w http.ResponseWriter, r *http.Request, id int64) (remoteTV, bool) {
	ps, err := s.remotesOf(r.Context(), info(r).Session.Key)
	if err != nil {
		s.internal(w, r, err)
		return remoteTV{}, false
	}
	for _, p := range ps {
		if p.ID == id {
			return p, true
		}
	}
	writeError(w, http.StatusNotFound, "not_paired", "This device is not paired with that TV.")
	return remoteTV{}, false
}

// stillPaired asks again, after a wait, what let a request at a TV in: that
// its sign-in still counts, and that it may still control that same TV.
func (s *Server) stillPaired(r *http.Request, p remoteTV) bool {
	ri, err := s.refreshStream(r)
	if err != nil {
		return false
	}
	ps, err := s.remotesOf(r.Context(), ri.Session.Key)
	return err == nil && slices.ContainsFunc(ps, func(x remoteTV) bool { return x.ID == p.ID && x.TV.Session == p.TV.Session })
}

// visibleItem is an item as the caller may see it, nil when it may not.
func (s *Server) visibleItem(ctx context.Context, ri *reqInfo, id int64) (*catalog.ItemSummary, error) {
	if id == 0 {
		return nil, nil
	}
	sums, err := s.Catalog.Summaries(ctx, ri.Policy, ri.Session.User.ID, []int64{id})
	if err != nil || len(sums) == 0 {
		return nil, err
	}
	return &sums[0], nil
}

// openable checks a title about to be sent to a TV against both ends'
// policies, and writes the refusal. One the caller may not see answers as if
// it did not exist.
func (s *Server) openable(w http.ResponseWriter, r *http.Request, tv remote.End, id int64) bool {
	item, err := s.visibleItem(r.Context(), info(r), id)
	if err != nil {
		s.internal(w, r, err)
		return false
	}
	if item == nil {
		writeError(w, http.StatusNotFound, "not_found", "Not found.")
		return false
	}
	if item.Kind != "movie" && item.Kind != "episode" {
		writeError(w, http.StatusUnprocessableEntity, "not_playable", "Choose a movie or an episode to play.")
		return false
	}
	pol, err := policy.Load(r.Context(), s.DB, tv.UserID, tv.IsAdmin)
	if err != nil {
		s.internal(w, r, err)
		return false
	}
	ok, err := s.Catalog.Visible(r.Context(), pol, id)
	if err != nil {
		s.internal(w, r, err)
		return false
	}
	if !ok {
		writeError(w, http.StatusForbidden, "not_allowed_on_tv", "The profile on that TV cannot watch this.")
	}
	return ok
}
