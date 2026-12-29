package api

import (
	"errors"
	"net/http"
	"net/url"
	"slices"
	"strconv"

	"github.com/pete-builds/vcrx-media-server/server/internal/updates"
)

func (s *Server) updatesGate(w http.ResponseWriter) bool {
	if s.Updates == nil {
		writeError(w, http.StatusNotFound, "not_found", "Updates are not available on this server.")
		return false
	}
	return true
}

// adminUpdates reports the update settings, the last check and what the apps
// are offered.
func (s *Server) adminUpdates(w http.ResponseWriter, _ *http.Request) {
	if s.updatesGate(w) {
		writeJSON(w, http.StatusOK, s.Updates.Status())
	}
}

// adminSetUpdates keeps the settings and applies them at once.
func (s *Server) adminSetUpdates(w http.ResponseWriter, r *http.Request) {
	if !s.updatesGate(w) {
		return
	}
	var in struct {
		Enabled       *bool `json:"enabled"`
		Prerelease    *bool `json:"prerelease"`
		IntervalHours *int  `json:"interval_hours"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if in.Enabled == nil || in.Prerelease == nil || in.IntervalHours == nil {
		writeError(w, http.StatusBadRequest, "bad_request", "enabled, prerelease and interval_hours are required.")
		return
	}
	err := s.Updates.Save(r.Context(), updates.Settings{Enabled: *in.Enabled, Prerelease: *in.Prerelease, IntervalHours: *in.IntervalHours})
	switch {
	case errors.Is(err, updates.ErrBadInterval):
		writeError(w, http.StatusBadRequest, "bad_request", "interval_hours must be 1 to "+strconv.Itoa(updates.MaxIntervalHours)+".")
	case err != nil:
		s.internal(w, r, err)
	default:
		s.adminUpdates(w, r)
	}
}

// adminCheckUpdates starts a check and does not wait for it.
func (s *Server) adminCheckUpdates(w http.ResponseWriter, _ *http.Request) {
	if !s.updatesGate(w) {
		return
	}
	switch err := s.Updates.CheckNow(); {
	case errors.Is(err, updates.ErrOff):
		writeError(w, http.StatusConflict, "updates_off", "Turn on update checks first.")
	case err != nil:
		writeError(w, http.StatusTooManyRequests, "too_soon", "The server checked less than a minute ago.")
	default:
		writeJSON(w, http.StatusAccepted, s.Updates.Status())
	}
}

// appPlatform is the app asking, tv or phone. A linked server runs no app of
// this server's, so it is refused; everyone who is signed in with an app may
// ask, invited devices too: a TV paired by its code is one.
func (s *Server) appPlatform(w http.ResponseWriter, r *http.Request) (string, bool) {
	if !s.updatesGate(w) {
		return "", false
	}
	if info(r).Session.Peer {
		writeError(w, http.StatusForbidden, "apps_only", "App updates are for this server's own apps.")
		return "", false
	}
	p := r.URL.Query().Get("platform")
	if !slices.Contains(updates.Platforms, p) {
		writeError(w, http.StatusBadRequest, "bad_request", "platform must be tv or phone.")
		return "", false
	}
	return p, true
}

// appUpdate tells an app the newest version the server can offer it. The app
// compares it with its own.
func (s *Server) appUpdate(w http.ResponseWriter, r *http.Request) {
	platform, ok := s.appPlatform(w, r)
	if !ok {
		return
	}
	o := s.Updates.Offer(platform)
	out := map[string]any{"server_version": s.Version, "api_version": apiVersion,
		"checks_on": o.ChecksOn, "last_checked": o.LastChecked, "app": nil}
	if o.App != nil {
		out["app"] = map[string]any{"version": o.App.Version, "size": o.App.Size, "sha256": o.App.SHA256, "notes": o.Notes,
			"url": "/api/v1/app-update/file?" + url.Values{"platform": {platform}, "sha256": {o.App.SHA256}}.Encode()}
	}
	writeJSON(w, http.StatusOK, out)
}

// appUpdateFile serves the app file that is offered now, named by its
// SHA-256, so a download never changes file half way.
func (s *Server) appUpdateFile(w http.ResponseWriter, r *http.Request) {
	platform, ok := s.appPlatform(w, r)
	if !ok {
		return
	}
	f, a, err := s.Updates.Open(platform, r.URL.Query().Get("sha256"))
	if errors.Is(err, updates.ErrNotOffered) {
		writeError(w, http.StatusNotFound, "not_found", "The server no longer offers that update. Look for updates again.")
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	defer func() { _ = f.Close() }()
	h := w.Header()
	h.Set("Content-Type", "application/vnd.android.package-archive")
	h.Set("Content-Disposition", `attachment; filename="`+a.FileName()+`"`)
	h.Set("Cache-Control", "private, no-cache")
	h.Set("ETag", `"`+a.SHA256+`"`)
	http.ServeContent(w, r, "", a.ModTime(), f)
}
