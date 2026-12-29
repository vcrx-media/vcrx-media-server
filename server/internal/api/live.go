package api

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/live"
	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

// Live is IPTV (milestone 11): the channels from the admin's playlists.
// Nil lists no channels, as if no playlist were set up.
type Live struct {
	Store     *live.Store
	Refresher *live.Refresher
	// LogoDir holds the channel logos the refresher fetched.
	LogoDir string
	// Streams pulls channels for watching; nil turns watching off.
	Streams *live.Streams
	// Art fetches and keeps programme artwork (live.NewArt); nil serves none.
	Art *live.Art
}

// liveRoutes are IPTV's routes. A viewer's routes list and show only what
// policy.CanWatchLive allows; stream and playlist URLs are never sent.
func (s *Server) liveRoutes() []route {
	return []route{
		{"GET", "/api/v1/live/channels", signedIn, s.liveChannels},
		{"GET", "/api/v1/live/channels/{channel_id}/logo", signedIn, s.liveLogo},
		{"GET", "/api/v1/live/channels/{channel_id}/art", signedIn, s.liveArt},
		{"PUT", "/api/v1/live/channels/{channel_id}/favourite", signedIn, s.liveFavourite(true)},
		{"DELETE", "/api/v1/live/channels/{channel_id}/favourite", signedIn, s.liveFavourite(false)},
		{"GET", "/api/v1/live/favourites", signedIn, s.liveFavourites},
		{"GET", "/api/v1/live/recent", signedIn, s.liveRecent},
		{"GET", "/api/v1/live/guide", signedIn, s.liveGuide},
		{"POST", "/api/v1/live/channels/{channel_id}/watch", signedIn, s.liveWatch},
		{"GET", "/api/v1/live/channels/{channel_id}/hls/{run}/index.m3u8", signedIn, s.liveWatchPlaylist},
		{"GET", "/api/v1/live/channels/{channel_id}/hls/{run}/stream.mp4", signedIn, s.liveWatchStream},
		{"GET", "/api/v1/live/channels/{channel_id}/hls/{run}/{segment}", signedIn, s.liveWatchSegment},
		{"POST", "/api/v1/live/channels/{channel_id}/hls/{run}/leave", signedIn, s.liveLeave},
		{"GET", "/api/v1/admin/live/sources", adminOnly, s.adminLiveSources},
		{"POST", "/api/v1/admin/live/sources", adminOnly, s.adminLiveAdd},
		{"PUT", "/api/v1/admin/live/sources/{source_id}", adminOnly, s.adminLiveEdit},
		{"DELETE", "/api/v1/admin/live/sources/{source_id}", adminOnly, s.adminLiveRemove},
		{"POST", "/api/v1/admin/live/sources/{source_id}/refresh", adminOnly, s.adminLiveRefresh},
		{"GET", "/api/v1/admin/live/channels", adminOnly, s.adminLiveChannels},
		{"PUT", "/api/v1/admin/live/channels/{channel_id}", adminOnly, s.adminLiveUpdate},
	}
}

func (s *Server) liveOn() bool { return s.Live != nil && s.Live.Store != nil }

func (s *Server) liveChannels(w http.ResponseWriter, r *http.Request) {
	if !s.liveOn() {
		writeJSON(w, http.StatusOK, map[string]any{"channels": []live.Channel{}})
		return
	}
	list, err := s.Live.Store.Channels(r.Context(), info(r).Policy.CanWatchLive())
	if err == nil {
		err = s.Live.Store.NowNext(r.Context(), list)
	}
	var providers []liveProvider
	if err == nil {
		providers, err = s.liveProviders(r.Context(), list)
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"channels": list, "providers": providers})
}

// liveProvider is a source as viewers see it: its name and how many of its
// channels may be pulled at once, never where it is read from.
type liveProvider struct {
	ID         int64  `json:"id"`
	Name       string `json:"name"`
	MaxStreams int    `json:"max_streams"`
}

// liveProviders lists the sources the channels come from, with the stream
// limit liveWatch enforces for each, so a client can pick a channel whose
// provider has a stream free (split screen on one-stream accounts).
func (s *Server) liveProviders(ctx context.Context, list []live.Channel) ([]liveProvider, error) {
	used := map[int64]bool{}
	for _, c := range list {
		used[c.ProviderID] = true
	}
	out := []liveProvider{}
	if len(used) == 0 {
		return out, nil
	}
	sources, err := s.liveSources(ctx)
	if err != nil {
		return nil, err
	}
	for _, src := range sources {
		if !used[src.ID] {
			continue
		}
		limit := 0
		if s.Live.Refresher != nil {
			limit = s.Live.Refresher.SourceMax(src.ID)
		}
		out = append(out, liveProvider{ID: src.ID, Name: src.Name, MaxStreams: limit})
	}
	return out, nil
}

// liveGuide is the grid: each channel the caller may watch with its
// programmes between from and to (Unix milliseconds; now to three hours on
// by default, at most a day). channels, a comma separated list of ids,
// narrows it to those, so a grid can load only what it shows.
func (s *Server) liveGuide(w http.ResponseWriter, r *http.Request) {
	now := time.Now()
	from, to := now, now.Add(3*time.Hour)
	if v := r.URL.Query().Get("from"); v != "" {
		ms, err := strconv.ParseInt(v, 10, 64)
		if err != nil {
			writeError(w, http.StatusBadRequest, "bad_request", "from is Unix milliseconds.")
			return
		}
		from = time.UnixMilli(ms)
		to = from.Add(3 * time.Hour)
	}
	if v := r.URL.Query().Get("to"); v != "" {
		ms, err := strconv.ParseInt(v, 10, 64)
		if err != nil {
			writeError(w, http.StatusBadRequest, "bad_request", "to is Unix milliseconds.")
			return
		}
		to = time.UnixMilli(ms)
	}
	if !to.After(from) || to.Sub(from) > live.MaxGuideWindow {
		writeError(w, http.StatusBadRequest, "bad_request", "to must be after from, and at most a day later.")
		return
	}
	var only []int64
	if r.URL.Query().Has("channels") {
		ids := strings.Split(r.URL.Query().Get("channels"), ",")
		for _, v := range ids {
			id, err := strconv.ParseInt(v, 10, 64)
			if err != nil || len(ids) > live.MaxGuideChannels {
				writeError(w, http.StatusBadRequest, "bad_request", fmt.Sprintf("channels is up to %d channel ids, comma separated.", live.MaxGuideChannels))
				return
			}
			only = append(only, id)
		}
	}
	if !s.liveOn() {
		writeJSON(w, http.StatusOK, map[string]any{"from": from.UnixMilli(), "to": to.UnixMilli(), "channels": []live.ChannelGuide{}})
		return
	}
	g, err := s.Live.Store.Guide(r.Context(), info(r).Policy.CanWatchLive(), from, to, only...)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"from": from.UnixMilli(), "to": to.UnixMilli(), "channels": g})
}

// logoTypes are the content types the refresher saves logos as, by extension.
var logoTypes = map[string]string{".png": "image/png", ".jpg": "image/jpeg", ".webp": "image/webp", ".gif": "image/gif"}

func (s *Server) liveLogo(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "channel_id")
	if !ok {
		return
	}
	if !s.liveOn() {
		writeError(w, http.StatusNotFound, "not_found", "Not found.")
		return
	}
	name, err := s.Live.Store.Logo(r.Context(), id, info(r).Policy.CanWatchLive())
	if errors.Is(err, live.ErrNotFound) {
		writeError(w, http.StatusNotFound, "not_found", "Not found.")
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	s.serveImage(w, r, s.Live.LogoDir, name)
}

// serveImage answers with a logo or programme picture the server saved in dir.
func (s *Server) serveImage(w http.ResponseWriter, r *http.Request, dir, name string) {
	ctype, known := logoTypes[filepath.Ext(name)]
	if !known || filepath.Base(name) != name {
		writeError(w, http.StatusNotFound, "not_found", "Not found.")
		return
	}
	f, err := os.Open(filepath.Join(dir, name)) //nolint:gosec // a name the server wrote, checked above
	if err != nil {
		writeError(w, http.StatusNotFound, "not_found", "Not found.")
		return
	}
	defer func() { _ = f.Close() }()
	fi, err := f.Stat()
	if err != nil {
		s.internal(w, r, err)
		return
	}
	w.Header().Set("Content-Type", ctype)
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Cache-Control", "private, max-age=86400")
	http.ServeContent(w, r, name, fi.ModTime(), f)
}

// liveArt is the artwork of the programme on a channel that starts at start
// (Unix milliseconds), as Program.has_art says there is. The server fetches
// it from the guide's link on the first ask, public addresses only, and the
// link never reaches the client.
func (s *Server) liveArt(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "channel_id")
	if !ok {
		return
	}
	start, err := strconv.ParseInt(r.URL.Query().Get("start"), 10, 64)
	if err != nil {
		writeError(w, http.StatusBadRequest, "bad_request", "start is the programme's start, Unix milliseconds.")
		return
	}
	if !s.liveOn() || s.Live.Art == nil {
		writeError(w, http.StatusNotFound, "not_found", "Not found.")
		return
	}
	loc, err := s.Live.Store.ProgramArt(r.Context(), id, start, info(r).Policy.CanWatchLive())
	if err == nil {
		var name string
		if name, err = s.Live.Art.File(r.Context(), loc); err == nil {
			s.serveImage(w, r, s.Live.Art.Dir, name)
			return
		}
	}
	switch {
	case errors.Is(err, live.ErrNotFound):
		writeError(w, http.StatusNotFound, "not_found", "Not found.")
	case r.Context().Err() != nil:
	default:
		s.internal(w, r, err)
	}
}

// liveFavourite adds the channel to the caller's favourites (on) or takes it
// off. 404 for a channel the caller may not watch.
func (s *Server) liveFavourite(on bool) func(http.ResponseWriter, *http.Request) {
	return func(w http.ResponseWriter, r *http.Request) {
		id, ok := pathID(w, r, "channel_id")
		if !ok {
			return
		}
		if !s.liveOn() {
			writeError(w, http.StatusNotFound, "not_found", "No such channel.")
			return
		}
		ri := info(r)
		err := s.Live.Store.SetFavourite(r.Context(), ri.Session.User.ID, id, on, ri.Policy.CanWatchLive())
		if errors.Is(err, live.ErrNotFound) {
			writeError(w, http.StatusNotFound, "not_found", "No such channel.")
			return
		}
		if err != nil {
			s.internal(w, r, err)
			return
		}
		w.WriteHeader(http.StatusNoContent)
	}
}

// liveFavourites lists the caller's favourite channels they may watch, in channel order.
func (s *Server) liveFavourites(w http.ResponseWriter, r *http.Request) {
	s.livePersonal(w, r, (*live.Store).Favourites)
}

// liveRecent lists the channels the caller started watching last, newest first.
func (s *Server) liveRecent(w http.ResponseWriter, r *http.Request) {
	s.livePersonal(w, r, (*live.Store).Recent)
}

func (s *Server) livePersonal(w http.ResponseWriter, r *http.Request, read func(*live.Store, context.Context, int64, bool) ([]live.Channel, error)) {
	if !s.liveOn() {
		writeJSON(w, http.StatusOK, map[string]any{"channels": []live.Channel{}})
		return
	}
	ri := info(r)
	list, err := read(s.Live.Store, r.Context(), ri.Session.User.ID, ri.Policy.CanWatchLive())
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"channels": list})
}

// liveSources lists every source for Settings: vcrx.yaml's (read-only, and
// marked retired once the file drops them) and the providers added there.
func (s *Server) liveSources(ctx context.Context) ([]live.Source, error) {
	if !s.liveOn() {
		return []live.Source{}, nil
	}
	if s.Live.Refresher != nil {
		return s.Live.Refresher.List(ctx)
	}
	return s.Live.Store.Sources(ctx)
}

func (s *Server) adminLiveSources(w http.ResponseWriter, r *http.Request) {
	sources, err := s.liveSources(r.Context())
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"sources": sources})
}

// liveSource answers with one source as listed, or 404.
func (s *Server) liveSource(w http.ResponseWriter, r *http.Request, code int, id int64) {
	sources, err := s.liveSources(r.Context())
	if err != nil {
		s.internal(w, r, err)
		return
	}
	for _, src := range sources {
		if src.ID == id {
			writeJSON(w, code, src)
			return
		}
	}
	writeError(w, http.StatusNotFound, "not_found", "No such IPTV provider.")
}

// readTimeout bounds a save's first read of a provider: it finishes even if
// the admin's browser goes away, and gives up after two minutes.
func readTimeout(r *http.Request) (context.Context, context.CancelFunc) {
	return context.WithTimeout(context.WithoutCancel(r.Context()), 2*time.Minute)
}

// liveProviderError answers a refused save. Messages never repeat a link.
func (s *Server) liveProviderError(w http.ResponseWriter, r *http.Request, err error) {
	var bad *live.InvalidError
	switch {
	case errors.As(err, &bad):
		writeError(w, http.StatusBadRequest, "bad_request", bad.Msg)
	case errors.Is(err, live.ErrNameTaken):
		writeError(w, http.StatusConflict, "name_taken", "Another IPTV provider, here or in vcrx.yaml, has that name.")
	case errors.Is(err, live.ErrFromConfig):
		writeError(w, http.StatusConflict, "from_config", "This provider is listed in vcrx.yaml; change or remove it there.")
	case errors.Is(err, live.ErrNotFound):
		writeError(w, http.StatusNotFound, "not_found", "No such IPTV provider.")
	case errors.Is(err, context.DeadlineExceeded):
		// The save waits for a read of the provider already running.
		writeError(w, http.StatusServiceUnavailable, "provider_busy", "The provider was being read and did not finish in time. Try again in a minute.")
	default:
		s.internal(w, r, err)
	}
}

// liveProvidersOn answers 404 when the server has no IPTV refresher.
func (s *Server) liveProvidersOn(w http.ResponseWriter) bool {
	if !s.liveOn() || s.Live.Refresher == nil {
		writeError(w, http.StatusNotFound, "not_found", "IPTV is not available on this server.")
		return false
	}
	return true
}

// adminLiveAdd adds a provider and reads its playlist and guide before
// answering, so its channels are listed when the answer arrives. A playlist
// that cannot be read is still added: 201 with the reason in last_error.
func (s *Server) adminLiveAdd(w http.ResponseWriter, r *http.Request) {
	var p live.Provider
	if !readJSON(w, r, &p) || !s.liveProvidersOn(w) {
		return
	}
	ctx, cancel := readTimeout(r)
	defer cancel()
	id, err := s.Live.Refresher.Add(ctx, p)
	if err != nil && id == 0 {
		s.liveProviderError(w, r, err)
		return
	}
	if err != nil {
		s.Log.Warn("live: a provider was added but its first read did not finish", "source", id, "err", err)
	}
	s.liveSource(w, r, http.StatusCreated, id)
}

// adminLiveEdit changes a provider added in Settings and reads it again.
// Empty playlist and guide keep the stored ones.
func (s *Server) adminLiveEdit(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "source_id")
	if !ok {
		return
	}
	var e live.ProviderEdit
	if !readJSON(w, r, &e) || !s.liveProvidersOn(w) {
		return
	}
	ctx, cancel := readTimeout(r)
	defer cancel()
	if err := s.Live.Refresher.Edit(ctx, id, e); err != nil {
		s.liveProviderError(w, r, err)
		return
	}
	s.liveSource(w, r, http.StatusOK, id)
}

// adminLiveRemove deletes a provider added in Settings with its channels and
// guide, and stops anyone watching one of them.
func (s *Server) adminLiveRemove(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "source_id")
	if !ok || !s.liveProvidersOn(w) {
		return
	}
	channels, err := s.Live.Refresher.Remove(r.Context(), id)
	if err != nil && channels == nil {
		s.liveProviderError(w, r, err)
		return
	}
	if s.Live.Streams != nil {
		for _, ch := range channels {
			s.Live.Streams.Stop(ch)
		}
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// adminLiveRefresh reads one playlist again now, then its guide and any new
// logos. It finishes even if the admin's browser goes away, and gives up
// after two minutes.
func (s *Server) adminLiveRefresh(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "source_id")
	if !ok {
		return
	}
	if !s.liveOn() || s.Live.Refresher == nil {
		writeError(w, http.StatusNotFound, "not_found", "No such playlist.")
		return
	}
	ctx, cancel := readTimeout(r)
	defer cancel()
	if err := s.Live.Refresher.ReadNow(ctx, id); errors.Is(err, live.ErrNotFound) {
		writeError(w, http.StatusNotFound, "not_found", "No such playlist.")
		return
	}
	// A failed read is the playlist's problem, not the server's: the reason
	// is in last_error and the channels are as they were.
	s.liveSource(w, r, http.StatusOK, id)
}

func (s *Server) adminLiveChannels(w http.ResponseWriter, r *http.Request) {
	list := []live.Channel{}
	if s.liveOn() {
		var err error
		if list, err = s.Live.Store.AllChannels(r.Context()); err != nil {
			s.internal(w, r, err)
			return
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"channels": list})
}

func (s *Server) adminLiveUpdate(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r, "channel_id")
	if !ok {
		return
	}
	var u live.ChannelUpdate
	if !readJSON(w, r, &u) {
		return
	}
	if u.Number != nil && len(*u.Number) > 16 {
		writeError(w, http.StatusBadRequest, "bad_request", "A channel number is at most 16 characters.")
		return
	}
	if !s.liveOn() {
		writeError(w, http.StatusNotFound, "not_found", "No such channel.")
		return
	}
	if err := s.Live.Store.Update(r.Context(), id, u); errors.Is(err, live.ErrNotFound) {
		writeError(w, http.StatusNotFound, "not_found", "No such channel.")
		return
	} else if err != nil {
		s.internal(w, r, err)
		return
	}
	if u.Enabled != nil && !*u.Enabled && s.Live.Streams != nil {
		// Turned off: whoever is watching it stops now.
		s.Live.Streams.Stop(id)
	}
	w.WriteHeader(http.StatusNoContent)
}

// liveTarget is the channel in the path, if the caller may watch it now.
// Every live request asks again, so a grant taken away or a channel turned
// off ends a viewer's stream at their next request.
func (s *Server) liveTarget(w http.ResponseWriter, r *http.Request) (live.WatchTarget, bool) {
	id, ok := pathID(w, r, "channel_id")
	if !ok {
		return live.WatchTarget{}, false
	}
	if !s.liveOn() || s.Live.Streams == nil {
		writeError(w, http.StatusNotFound, "not_found", "No such channel.")
		return live.WatchTarget{}, false
	}
	t, err := s.Live.Store.WatchTarget(r.Context(), id, info(r).Policy.CanWatchLive())
	if errors.Is(err, live.ErrNotFound) {
		writeError(w, http.StatusNotFound, "not_found", "No such channel.")
		return live.WatchTarget{}, false
	}
	if err != nil {
		s.internal(w, r, err)
		return live.WatchTarget{}, false
	}
	return t, true
}

// viewer is who is watching: one per signed-in device, so the same account on
// a TV and a phone are two viewers of a pull. It goes by the sign-in's key, as
// the row id of one that ended is given to a later one. Never log it.
func viewer(r *http.Request) string { return string(info(r).Session.Key[:]) }

// liveLeave takes the caller off a channel's pull. The pull stops when its
// last viewer leaves, so changing channel frees a stream at once instead of
// holding it until the minute without requests runs out.
func (s *Server) liveLeave(w http.ResponseWriter, r *http.Request) {
	t, ok := s.liveTarget(w, r)
	if !ok {
		return
	}
	if err := s.Live.Streams.Leave(t.Channel, r.PathValue("run"), viewer(r)); err != nil {
		writeError(w, http.StatusNotFound, "not_found", "That stream has ended. Ask to watch the channel again.")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// maySplitScreen: split-screen size is a conversion, so it asks the account's
// permission to convert.
func maySplitScreen(pol policy.Policy) bool { return pol.IsAdmin || pol.AllowTranscode }

func refuseSplitScreen(w http.ResponseWriter) {
	writeError(w, http.StatusForbidden, "playback_refused",
		"Split screen needs converting on the server, and your account is not allowed to do that. Watch one channel, or ask the owner.")
}

// liveRun is liveTarget for a pull already running: a split-screen one also
// asks the converting permission again, and a viewer who lost it leaves the
// pull, so it stops at once when nobody else is watching.
func (s *Server) liveRun(w http.ResponseWriter, r *http.Request) (live.WatchTarget, bool) {
	t, ok := s.liveTarget(w, r)
	if !ok {
		return t, false
	}
	run := r.PathValue("run")
	if s.Live.Streams.IsSmall(t.Channel, run) && !maySplitScreen(info(r).Policy) {
		_ = s.Live.Streams.Leave(t.Channel, run, viewer(r)) // already gone is as good
		refuseSplitScreen(w)
		return live.WatchTarget{}, false
	}
	return t, true
}

// liveWatch starts the channel's pull, or joins the one running, and
// answers with the playlist to play.
func (s *Server) liveWatch(w http.ResponseWriter, r *http.Request) {
	t, ok := s.liveTarget(w, r)
	if !ok {
		return
	}
	// Asked before joining a pull someone else already runs, too. Where the
	// server does not shrink, a small request gets the channel as it is.
	small := r.URL.Query().Get("size") == "small"
	if small && s.Live.Streams.Shrink && !maySplitScreen(info(r).Policy) {
		refuseSplitScreen(w)
		return
	}
	max := 0
	if s.Live.Refresher != nil {
		max = s.Live.Refresher.SourceMax(t.Source)
	}
	run, err := s.Live.Streams.Watch(r.Context(), live.WatchRequest{Channel: t.Channel, Source: t.Source, SourceMax: max, URL: t.URL,
		Playlist: t.Playlist, Viewer: viewer(r), Small: small})
	switch {
	case errors.Is(err, live.ErrBusy):
		writeError(w, http.StatusConflict, "streams_busy", "Every live stream is in use. Try again when someone stops watching a channel.")
		return
	case errors.Is(err, live.ErrSmallBusy):
		writeError(w, http.StatusConflict, "split_screen_busy", "The server is converting as many split-screen channels as it can. Watch one channel, or try again when another split screen closes.")
		return
	case errors.Is(err, live.ErrRefusedAddress):
		s.Log.Warn("live: refused a stream address", "channel", t.Channel)
		writeError(w, http.StatusBadGateway, "stream_refused", "This channel's stream points somewhere the server will not go.")
		return
	case err != nil:
		s.Log.Warn("live: could not start a channel", "channel", t.Channel, "err", err)
		writeError(w, http.StatusBadGateway, "stream_failed", "The channel's stream could not be started.")
		return
	}
	// Recently watched is the server's own record of a start, never the client's say.
	if err := s.Live.Store.RecordWatched(r.Context(), info(r).Session.User.ID, t.Channel); err != nil {
		s.Log.Warn("live: could not note a channel as recently watched", "channel", t.Channel, "err", err)
	}
	writeJSON(w, http.StatusOK, map[string]any{"run": run,
		"playlist": fmt.Sprintf("/api/v1/live/channels/%d/hls/%s/index.m3u8", t.Channel, run)})
}

func (s *Server) liveWatchPlaylist(w http.ResponseWriter, r *http.Request) {
	t, ok := s.liveRun(w, r)
	if !ok {
		return
	}
	b, err := s.Live.Streams.Playlist(r.Context(), t.Channel, r.PathValue("run"), viewer(r))
	switch {
	case errors.Is(err, live.ErrNoStream):
		writeError(w, http.StatusNotFound, "not_found", "That stream has ended. Ask to watch the channel again.")
		return
	case errors.Is(err, context.Canceled):
		return
	case err != nil:
		s.Log.Warn("live: playlist", "channel", t.Channel, "err", err)
		writeError(w, http.StatusBadGateway, "stream_failed", "The channel's stream is not playing.")
		return
	}
	w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	_, _ = w.Write(b)
}

// liveWatchStream is the same pull as one endless fragmented MP4, for
// browsers that have no HLS (every one but Safari). It asks the sign-in and
// the grant again every few segments.
func (s *Server) liveWatchStream(w http.ResponseWriter, r *http.Request) {
	t, ok := s.liveRun(w, r)
	if !ok {
		return
	}
	run := r.PathValue("run")
	small := s.Live.Streams.IsSmall(t.Channel, run)
	allowed := func() bool {
		// Read again: this one request can last for hours.
		ri, err := s.refreshStream(r)
		if err != nil && !errors.Is(err, auth.ErrInvalidToken) {
			return false
		}
		if err == nil && (!small || maySplitScreen(ri.Policy)) {
			_, err = s.Live.Store.WatchTarget(r.Context(), t.Channel, ri.Policy.CanWatchLive())
			if !errors.Is(err, live.ErrNotFound) {
				return err == nil
			}
		}
		// Signed out or refused, not a failed read or a closed connection: off the pull
		// now, not after a minute without requests.
		_ = s.Live.Streams.Leave(t.Channel, run, viewer(r))
		return false
	}
	// Headers go out with the first bytes, once the pull has some.
	hw := &lazyHeaders{w: w}
	flush := func() {
		if f, ok := w.(http.Flusher); ok {
			f.Flush()
		}
	}
	err := s.Live.Streams.Follow(r.Context(), t.Channel, run, viewer(r), hw, flush, allowed)
	if hw.started {
		return // mid-stream, an end is just the end
	}
	switch {
	case errors.Is(err, live.ErrNoStream):
		writeError(w, http.StatusNotFound, "not_found", "That stream has ended. Ask to watch the channel again.")
	case err != nil && !errors.Is(err, context.Canceled):
		s.Log.Warn("live: stream", "channel", t.Channel, "err", err)
		writeError(w, http.StatusBadGateway, "stream_failed", "The channel's stream is not playing.")
	}
}

// lazyHeaders sets the stream's headers on its first write.
type lazyHeaders struct {
	w       http.ResponseWriter
	started bool
}

func (l *lazyHeaders) Write(p []byte) (int, error) {
	if !l.started {
		l.started = true
		h := l.w.Header()
		h.Set("Content-Type", "video/mp4")
		h.Set("Cache-Control", "no-store")
		h.Set("X-Content-Type-Options", "nosniff")
	}
	return l.w.Write(p)
}

func (s *Server) liveWatchSegment(w http.ResponseWriter, r *http.Request) {
	t, ok := s.liveRun(w, r)
	if !ok {
		return
	}
	path, err := s.Live.Streams.Segment(t.Channel, r.PathValue("run"), viewer(r), r.PathValue("segment"))
	if err != nil {
		writeError(w, http.StatusNotFound, "not_found", "No such segment.")
		return
	}
	f, err := os.Open(path) //nolint:gosec // a name the stream's playlist uses, checked by Segment
	if err != nil {
		// Slid out of the playlist and deleted, or not written yet.
		writeError(w, http.StatusNotFound, "not_found", "No such segment.")
		return
	}
	defer func() { _ = f.Close() }()
	w.Header().Set("Content-Type", "video/mp4")
	w.Header().Set("Cache-Control", "private, max-age=60")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	http.ServeContent(w, r, "", time.Time{}, f)
}
