package api

import (
	"errors"
	"net/http"

	"github.com/pete-builds/vcrx-media-server/server/internal/catalog"
)

// The caller's own titles: watchlist, ratings and named lists
// (catalog/mytitles.go). Both the watchlist and the lists are Home rows too.

// myTitlesErr answers what the caller can put right, and leaves the rest to notFoundOr.
func (s *Server) myTitlesErr(w http.ResponseWriter, r *http.Request, err error) {
	switch {
	case errors.Is(err, catalog.ErrRating):
		writeError(w, http.StatusBadRequest, "bad_request", "A rating is a number from 1 to 10.")
	case errors.Is(err, catalog.ErrListName):
		writeError(w, http.StatusBadRequest, "bad_request", "A list's name must be 1 to 60 characters.")
	case errors.Is(err, catalog.ErrListExists):
		writeError(w, http.StatusConflict, "list_exists", "You already have a list with that name.")
	case errors.Is(err, catalog.ErrListsFull):
		writeError(w, http.StatusConflict, "list_full", "That is as many as fit. Take something out first.")
	default:
		s.notFoundOr(w, r, err)
	}
}

// done answers 204, or the error.
func (s *Server) done(w http.ResponseWriter, r *http.Request, err error) {
	if err != nil {
		s.myTitlesErr(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) addToWatchlist(w http.ResponseWriter, r *http.Request) { s.setWatchlisted(w, r, true) }
func (s *Server) takeOffWatchlist(w http.ResponseWriter, r *http.Request) {
	s.setWatchlisted(w, r, false)
}

func (s *Server) setWatchlisted(w http.ResponseWriter, r *http.Request, on bool) {
	id, ok := pathID(w, r, "item_id")
	if !ok {
		return
	}
	ri := info(r)
	s.done(w, r, s.Catalog.SetWatchlisted(r.Context(), ri.Policy, ri.Session.User.ID, id, on))
}

func (s *Server) rateItem(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "item_id")
	if !ok {
		return
	}
	var req struct {
		Rating int `json:"rating"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.Rating == 0 {
		s.myTitlesErr(w, r, catalog.ErrRating)
		return
	}
	ri := info(r)
	s.done(w, r, s.Catalog.SetRating(r.Context(), ri.Policy, ri.Session.User.ID, id, req.Rating))
}

func (s *Server) unrateItem(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "item_id")
	if !ok {
		return
	}
	ri := info(r)
	s.done(w, r, s.Catalog.SetRating(r.Context(), ri.Policy, ri.Session.User.ID, id, 0))
}

func (s *Server) userLists(w http.ResponseWriter, r *http.Request) {
	ri := info(r)
	lists, err := s.Catalog.UserLists(r.Context(), ri.Policy, ri.Session.User.ID, int64(queryInt(r, "item_id", 0)))
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"lists": lists})
}

func (s *Server) createList(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name   string `json:"name"`
		ItemID int64  `json:"item_id"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	ri := info(r)
	list, err := s.Catalog.CreateList(r.Context(), ri.Policy, ri.Session.User.ID, req.Name, req.ItemID)
	if err != nil {
		s.myTitlesErr(w, r, err)
		return
	}
	writeJSON(w, http.StatusCreated, list)
}

func (s *Server) userList(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "list_id")
	if !ok {
		return
	}
	ri := info(r)
	list, err := s.Catalog.UserList(r.Context(), ri.Policy, ri.Session.User.ID, id)
	if err != nil {
		s.notFoundOr(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, list)
}

func (s *Server) deleteList(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "list_id")
	if !ok {
		return
	}
	s.done(w, r, s.Catalog.DeleteList(r.Context(), info(r).Session.User.ID, id))
}

func (s *Server) addToList(w http.ResponseWriter, r *http.Request)   { s.setInList(w, r, true) }
func (s *Server) takeOffList(w http.ResponseWriter, r *http.Request) { s.setInList(w, r, false) }

func (s *Server) setInList(w http.ResponseWriter, r *http.Request, in bool) {
	list, ok := pathID(w, r, "list_id")
	if !ok {
		return
	}
	item, ok := pathID(w, r, "item_id")
	if !ok {
		return
	}
	ri := info(r)
	s.done(w, r, s.Catalog.SetInList(r.Context(), ri.Policy, ri.Session.User.ID, list, item, in))
}
