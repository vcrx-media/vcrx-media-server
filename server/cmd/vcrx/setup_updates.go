package main

import (
	"context"
	"fmt"
	"os"
	"slices"

	"github.com/pete-builds/vcrx-media-server/server/internal/podcasts"
	"github.com/pete-builds/vcrx-media-server/server/internal/updates"
)

// setupUpdates adds the look for new releases: off until updates.enabled or
// an admin turns it on. GitHub is read through the podcasts guard.
func (s *server) setupUpdates(ctx context.Context) error {
	cfg := s.cfg.Updates
	u, err := updates.New(ctx, updates.Options{DB: s.db, Log: s.log.With("component", "updates"), Version: version, Install: installedBy(),
		Default: updates.Settings{Enabled: cfg.Enabled, Prerelease: cfg.Prerelease, IntervalHours: cfg.IntervalHours},
		Folder:  s.cfg.UpdatesDir(), CacheDir: s.cfg.UpdatesCacheDir(),
		BaseURL: cfg.BaseURL, Guard: podcasts.Guard{AllowHosts: cfg.AllowHosts}})
	if err != nil {
		return fmt.Errorf("updates: %w", err)
	}
	if cfg.BaseURL != "" || len(cfg.AllowHosts) > 0 {
		s.log.Warn("updates.base_url or allow_hosts is set; for development only", "base_url", cfg.BaseURL, "hosts", cfg.AllowHosts)
	}
	go u.Run(ctx)
	s.api.Updates = u
	return nil
}

// installs are the words installedBy knows; openapi.yaml lists the same.
var installs = []string{"docker", "clone", "synology", "linux", "homebrew"}

// installedBy is what VCRX's own packaging says about itself (the image, the
// clone's compose file, the Linux service, the Homebrew formula and the
// Synology project each set VCRX_INSTALL). It is never guessed from the machine.
func installedBy() string {
	v := os.Getenv("VCRX_INSTALL")
	if slices.Contains(installs, v) {
		return v
	}
	return ""
}
