package main

import (
	"context"
	"fmt"
	"os"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/api"
	"github.com/pete-builds/vcrx-media-server/server/internal/live"
)

// setupIPTV reads the playlists and starts the shared channel streams.
func (s *server) setupIPTV(ctx context.Context) error {
	cfg, log := s.cfg, s.log
	// IPTV: the admin's M3U playlists, from vcrx.yaml and from Settings > IPTV,
	// read now and every refresh_hours. Logos come only from public addresses
	// (a playlist names them).
	liveStore := &live.Store{DB: s.db}
	var sources []live.SourceSpec
	for _, src := range cfg.LiveTV.Sources {
		sources = append(sources, live.SourceSpec{Name: src.Name, Location: src.Location, Guide: src.GuideLocation, MaxStreams: src.MaxStreams})
	}
	s.liveSources = &live.Refresher{Store: liveStore, Sources: sources, Interval: cfg.LiveRefreshInterval(), GuideInterval: cfg.LiveGuideInterval(),
		LogoDir: cfg.LogoCacheDir(),
		Log:     log.With("component", "live"), Logos: live.PublicOnlyClient(10 * time.Second),
		// A provider added in Settings may name a file only in the config
		// folder (where a script can write one) or under a media root.
		FileRoots: append([]string{cfg.ConfigDir}, cfg.MediaRoots...)}
	if err := s.liveSources.Start(ctx); err != nil {
		return err
	}
	streams := &live.Streams{FFmpeg: cfg.FFmpegPath, Root: cfg.LiveStreamDir(), Log: log.With("component", "live"), MaxStreams: cfg.LiveMaxStreams(),
		Shrink: s.playback.CanTranscode, MaxSmall: cfg.MaxTranscodes}
	if err := os.MkdirAll(streams.Root, 0o700); err != nil {
		return fmt.Errorf("live stream directory: %w", err)
	}
	go streams.Run(ctx)
	// Programme artwork is fetched when first asked for, from public addresses only.
	programmeArt := live.NewArt(cfg.ProgrammeArtDir())
	s.api.Live = &api.Live{Store: liveStore, Refresher: s.liveSources, LogoDir: cfg.LogoCacheDir(), Streams: streams, Art: programmeArt}
	return nil
}
