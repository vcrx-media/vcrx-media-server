package main

import (
	"context"

	"github.com/pete-builds/vcrx-media-server/server/internal/api"
	"github.com/pete-builds/vcrx-media-server/server/internal/lma"
	"github.com/pete-builds/vcrx-media-server/server/internal/podcasts"
)

// setupPodcasts adds podcast subscriptions.
func (s *server) setupPodcasts(ctx context.Context) {
	cfg, log := s.cfg, s.log
	// Podcasts: off unless podcasts.enabled. Every feed, image and episode is
	// fetched through a guard that refuses non-public addresses at dial time.
	if cfg.Podcasts.Enabled {
		pods := podcasts.NewService(&podcasts.Store{DB: s.db}, podcasts.Guard{AllowHosts: cfg.Podcasts.AllowHosts}, cfg.PodcastArtDir())
		pods.Interval, pods.MaxEpisodes, pods.Search = cfg.PodcastRefreshInterval(), cfg.Podcasts.MaxEpisodes, cfg.Podcasts.Search
		pods.UserAgent, pods.Log = "VCRX/"+version+" (podcasts)", log.With("component", "podcasts")
		devPodcastDirectory(pods, log)
		if len(cfg.Podcasts.AllowHosts) > 0 {
			log.Warn("podcasts.allow_hosts is set: those hosts are fetched even on private addresses; for development only", "hosts", cfg.Podcasts.AllowHosts)
		}
		go pods.Run(ctx)
		s.api.Podcasts = &api.Podcasts{Service: pods}
		log.Info("podcasts on", "search", cfg.Podcasts.Search)
	}
}

// setupLiveMusicArchive adds archive.org concerts.
func (s *server) setupLiveMusicArchive() {
	cfg, log := s.cfg, s.log
	// Live Music Archive: off unless live_music_archive.enabled. archive.org is
	// read through the podcasts guard: public addresses only, redirects rechecked.
	if lmaCfg := cfg.LiveMusicArchive; lmaCfg.Enabled {
		archive := lma.New(lmaCfg.BaseURL, podcasts.Guard{AllowHosts: lmaCfg.AllowHosts})
		archive.UserAgent = "VCRX/" + version + " (live music archive)"
		if len(lmaCfg.Featured) > 0 {
			archive.Featured = lmaCfg.Featured
		}
		if lmaCfg.BaseURL != "" || len(lmaCfg.AllowHosts) > 0 {
			log.Warn("live_music_archive.base_url or allow_hosts is set; for development only", "base_url", lmaCfg.BaseURL, "hosts", lmaCfg.AllowHosts)
		}
		s.api.LMA = archive
		log.Info("live music archive on")
	}
}
