package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/activity"
	"github.com/pete-builds/vcrx-media-server/server/internal/admin"
	"github.com/pete-builds/vcrx-media-server/server/internal/api"
	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/db"
	"github.com/pete-builds/vcrx-media-server/server/internal/preroll"
	"github.com/pete-builds/vcrx-media-server/server/internal/subtitles"
)

// setupAPI makes the HTTP API over the services set up before it. Optional
// features then fill in their own fields of s.api.
func (s *server) setupAPI(ctx context.Context) error {
	cfg, log := s.cfg, s.log
	// The server's stable identity, made once: the apps tell servers apart
	// by it (GET /api/v1/server, and TXT id in the mDNS advert).
	serverID, err := db.ServerID(ctx, s.db)
	if err != nil {
		return fmt.Errorf("server id: %w", err)
	}
	s.auth = &auth.Store{DB: s.db, TTL: cfg.SessionTTL}
	s.api = &api.Server{
		DB: s.db, Log: log.With("component", "http"), Version: version, ServerName: cfg.ServerName, ServerID: serverID,
		Auth: s.auth, Limiter: auth.NewLimiter(10, 15*time.Minute), Catalog: s.catalog, Playback: s.playback,
		Artwork: s.art, Admin: s.admin, Scans: scanAdapter{s.scans},
		Activity: &activity.Service{DB: s.db}, Webhooks: s.hooks, Remux: s.remux, Hardware: s.hardware, HLS: s.hls, WebDir: os.Getenv("VCRX_WEB_DIR"),
		Subtitles:        subtitles.New(cfg.SubtitleCacheDir(), cfg.FFmpegPath, log.With("component", "subtitles")),
		SubSearch:        s.subs,
		LibraryRoots:     func(ctx context.Context) (map[string]string, error) { return rootStates(ctx, s.admin) },
		AdminAllowRemote: cfg.AdminAllowRemote, TrustedProxies: s.proxies,
		AutoSignInUser: cfg.AutoSignInUser, TrustedNetworks: s.trustedNets, AllowedHosts: cfg.AllowedHosts,
		TrailersYouTube: cfg.YouTubeTrailers(), Prerolls: preroll.Folder{Dir: cfg.PrerollDir},
	}
	s.api.SmartCollections = s.smart
	s.api.MarkerHours = s.markerHours
	if s.markerJob != nil {
		s.api.Markers = s.markerJob
	}
	s.backups = &nightlyBackup{dir: cfg.BackupDir(), started: time.Now()}
	s.api.BackupState = func() string { return s.backups.state(time.Now()) }
	return nil
}

// rootStates answers the readiness check: each library root must list, quickly.
func rootStates(ctx context.Context, adm *admin.Admin) (map[string]string, error) {
	libs, err := adm.Libraries(ctx)
	if err != nil {
		return nil, err
	}
	out := map[string]string{}
	for _, l := range libs {
		res := make(chan string, 1)
		go func(root string) {
			f, err := os.Open(root)
			if err != nil {
				res <- "unreachable: " + err.Error()
				return
			}
			defer func() { _ = f.Close() }()
			if _, err := f.Readdirnames(1); err != nil && !errors.Is(err, io.EOF) {
				res <- "unreadable: " + err.Error()
				return
			}
			res <- "ok"
		}(l.RootPath)
		select {
		case s := <-res:
			out[l.Name] = s
		case <-ctx.Done():
			out[l.Name] = "timed out"
		}
	}
	return out, nil
}
