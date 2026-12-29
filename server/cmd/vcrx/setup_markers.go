package main

import (
	"context"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/library"
	"github.com/pete-builds/vcrx-media-server/server/internal/markers"
)

// setupMarkers starts intro and credits detection.
func (s *server) setupMarkers(ctx context.Context) {
	cfg, log := s.cfg, s.log
	s.markerHours, _ = markers.ParseHours(cfg.MarkerHours) // validated by config.Load
	if cfg.DetectMarkers {
		s.markerJob = &markers.Job{DB: s.db, Decoder: markers.Decoder{FFmpeg: cfg.FFmpegPath, FFprobe: cfg.FFprobePath},
			CacheDir: cfg.CacheDir, Log: log.With("component", "markers"), Hours: s.markerHours,
			IntroWindow: time.Duration(cfg.MarkerIntroMinutes) * time.Minute, CreditsWindow: time.Duration(cfg.MarkerCreditsMinutes) * time.Minute,
			Busy: s.scans.Running, InitialDelay: time.Minute}
		// A scan that adds episodes starts a pass at once (still only inside the hours).
		added := s.scanner.OnAdded
		s.scanner.OnAdded = func(ctx context.Context, lib library.Library, run library.Run, idsAbove int64) {
			if added != nil {
				added(ctx, lib, run, idsAbove)
			}
			if lib.Kind == "show" {
				s.markerJob.Wake()
			}
		}
		go s.markerJob.Run(ctx)
		log.Info("intro and credits detection on", "hours", s.markerHours.String())
	} else {
		log.Info("intro and credits detection is off (detect_markers: false)")
	}
}
