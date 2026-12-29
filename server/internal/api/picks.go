package api

import (
	"errors"
	"net/http"

	"github.com/pete-builds/vcrx-media-server/server/internal/catalog"
	"github.com/pete-builds/vcrx-media-server/server/internal/household"
	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

// "What should we watch?" (docs/RECOMMENDATIONS.md): picks for the caller, or
// for them and other household profiles that agreed to be included. An invited
// device gets picks from what it may see and nothing of the household.

// maxPicksWith is how many other profiles one request may include.
const maxPicksWith = 10

// picksPersonJSON is a profile the caller may include.
type picksPersonJSON struct {
	ID        int64   `json:"id"`
	Name      string  `json:"name"`
	Kid       bool    `json:"kid"`
	Color     string  `json:"color"`
	AvatarURL *string `json:"avatar_url"`
}

// picksSharingJSON is the caller's own side of it: whether others may include
// them, and whether that is theirs to change (a kid's is an admin's).
type picksSharingJSON struct {
	On        bool `json:"on"`
	CanChange bool `json:"can_change"`
}

func (s *Server) picksOptions(w http.ResponseWriter, r *http.Request) {
	ri := info(r)
	opts, err := s.Catalog.PicksOptions(r.Context(), ri.Policy, ri.Session.User.ID)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	out := struct {
		catalog.PicksOptions
		People []picksPersonJSON `json:"people"`
		// Sharing is null for anyone outside the household.
		Sharing *picksSharingJSON `json:"sharing"`
	}{PicksOptions: opts, People: []picksPersonJSON{}}
	member, err := s.inHousehold(r.Context(), ri.Session)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	if member {
		members, err := s.Household.Members(r.Context())
		if err != nil {
			s.internal(w, r, err)
			return
		}
		for _, m := range members {
			switch {
			case m.ID == ri.Session.User.ID:
				out.Sharing = &picksSharingJSON{On: m.SharedPicks, CanChange: !m.Kid}
			case m.SharedPicks:
				out.People = append(out.People, picksPersonJSON{ID: m.ID, Name: profileName(m), Kid: m.Kid, Color: m.Color, AvatarURL: avatarURL(m)})
			}
		}
	}
	writeJSON(w, http.StatusOK, out)
}

func (s *Server) picks(w http.ResponseWriter, r *http.Request) {
	var req struct {
		catalog.PicksQuery
		// With are the other profiles watching.
		With []int64 `json:"with"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	others, ok := s.picksWith(w, r, req.With)
	if !ok {
		return
	}
	ri := info(r)
	out, err := s.Catalog.Picks(r.Context(), ri.Policy, ri.Session.User.ID, others, req.PicksQuery)
	if errors.Is(err, catalog.ErrPicksQuery) {
		writeError(w, http.StatusBadRequest, "bad_request", err.Error())
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, out)
}

// picksWith loads the policy of each profile the caller includes, or writes the
// refusal. Only a household member may include anyone, and only a profile that
// agreed; one that did not, is disabled, is outside the household or does not
// exist gets the same answer.
func (s *Server) picksWith(w http.ResponseWriter, r *http.Request, ids []int64) ([]policy.Policy, bool) {
	if len(ids) == 0 {
		return nil, true
	}
	ri := info(r)
	member, err := s.inHousehold(r.Context(), ri.Session)
	if err != nil {
		s.internal(w, r, err)
		return nil, false
	}
	if !member {
		writeError(w, http.StatusForbidden, "not_household", "Only members of the household can pick for each other.")
		return nil, false
	}
	if len(ids) > maxPicksWith {
		writeError(w, http.StatusBadRequest, "bad_request", "Too many people for one pick.")
		return nil, false
	}
	var pols []policy.Policy
	for _, id := range ids {
		if id == ri.Session.User.ID {
			continue
		}
		p, err := s.Household.Get(r.Context(), id)
		if err != nil && !errors.Is(err, household.ErrNotFound) {
			s.internal(w, r, err)
			return nil, false
		}
		if err != nil || !p.Household || p.Disabled || !p.SharedPicks {
			writeError(w, http.StatusForbidden, "not_sharing", "Someone you picked is not sharing picks. Choose who is watching again.")
			return nil, false
		}
		pol, err := policy.Load(r.Context(), s.DB, p.ID, p.IsAdmin)
		if err != nil {
			s.internal(w, r, err)
			return nil, false
		}
		pols = append(pols, pol)
	}
	return pols, true
}

func (s *Server) dismissedPicks(w http.ResponseWriter, r *http.Request) {
	ri := info(r)
	items, err := s.Catalog.DismissedPicks(r.Context(), ri.Policy, ri.Session.User.ID)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"items": items})
}

func (s *Server) dismissPick(w http.ResponseWriter, r *http.Request)   { s.setDismissed(w, r, true) }
func (s *Server) undismissPick(w http.ResponseWriter, r *http.Request) { s.setDismissed(w, r, false) }

func (s *Server) setDismissed(w http.ResponseWriter, r *http.Request, dismissed bool) {
	id, ok := pathID(w, r, "item_id")
	if !ok {
		return
	}
	ri := info(r)
	if err := s.Catalog.DismissPick(r.Context(), ri.Policy, ri.Session.User.ID, id, dismissed); err != nil {
		s.notFoundOr(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// setSharedPicks is a profile's own choice to be included in others' picks.
func (s *Server) setSharedPicks(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Shared *bool `json:"shared"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.Shared == nil {
		writeError(w, http.StatusBadRequest, "bad_request", "shared must be true or false.")
		return
	}
	c, ok := s.caller(w, r)
	if !ok {
		return
	}
	if c.Kid {
		writeError(w, http.StatusForbidden, "ask_admin", "An admin decides this for a kid's profile.")
		return
	}
	err := s.Household.SetSharedPicks(r.Context(), c.ID, *req.Shared)
	if errors.Is(err, household.ErrNotYours) {
		writeError(w, http.StatusForbidden, "ask_admin", "An admin has just changed this profile. Ask them.")
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
