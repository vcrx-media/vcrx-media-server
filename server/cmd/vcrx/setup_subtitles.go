package main

import (
	"context"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/library"
	"github.com/pete-builds/vcrx-media-server/server/internal/opensubtitles"
	"github.com/pete-builds/vcrx-media-server/server/internal/subsearch"
)

// setupSubtitles sets up subtitle search; new titles start the automatic fetch.
func (s *server) setupSubtitles(ctx context.Context) {
	s.subs = subtitleSearch(ctx, s.app, version)
	if s.cfg.SubtitleAutoFetch && s.subs.CanDownload() {
		prev := s.scanner.OnAdded
		s.scanner.OnAdded = func(ctx context.Context, lib library.Library, run library.Run, idsAbove int64) {
			if prev != nil {
				prev(ctx, lib, run, idsAbove)
			}
			s.subs.Kick()
		}
	}
}

// subtitleSearch sets up OpenSubtitles search, off without an API key, and
// starts the automatic fetch when it is turned on and downloads can work.
func subtitleSearch(ctx context.Context, a *app, version string) *subsearch.Service {
	cfg, log := a.cfg, a.log
	var provider subsearch.Provider
	switch {
	case cfg.OpenSubtitlesStub:
		provider = opensubtitles.NewStub()
		log.Warn("subtitle search uses the offline stub (VCRX_OPENSUBTITLES_STUB): results are invented, for development only")
	case cfg.OpenSubtitlesAPIKey != "":
		provider = opensubtitles.New(cfg.OpenSubtitlesAPIKey, cfg.OpenSubtitlesUsername, cfg.OpenSubtitlesPassword, "VCRX v"+version)
	}
	subs := subsearch.New(a.db, provider, cfg.SubtitleDownloadDir(), cfg.SubtitleLanguages, log.With("component", "subsearch"))
	switch {
	case provider == nil:
		log.Info("subtitle search is off: set VCRX_OPENSUBTITLES_API_KEY to search OpenSubtitles")
		return subs
	case !subs.CanDownload():
		log.Warn("subtitle search is on but downloads are off: set VCRX_OPENSUBTITLES_USERNAME and VCRX_OPENSUBTITLES_PASSWORD")
	default:
		log.Info("subtitle search on", "languages", subs.Languages, "auto_fetch", cfg.SubtitleAutoFetch)
	}
	if cfg.SubtitleAutoFetch && subs.CanDownload() {
		if err := subs.InitAuto(ctx); err != nil {
			log.Error("automatic subtitle fetch off", "err", err)
			return subs
		}
		go subs.RunAuto(ctx, 30*time.Minute)
	}
	return subs
}
