package main

import (
	"context"
	"fmt"
	"os"
	"slices"

	"github.com/pete-builds/vcrx-media-server/server/internal/podcasts"
	"github.com/pete-builds/vcrx-media-server/server/internal/updates"
)

// startUpdates sets up the look for new releases: off until updates.enabled
// or an admin turns it on. GitHub is read through the podcasts guard.
func startUpdates(ctx context.Context, a *app, version string) (*updates.Service, error) {
	cfg := a.cfg.Updates
	u, err := updates.New(ctx, updates.Options{DB: a.db, Log: a.log.With("component", "updates"), Version: version, Install: installedBy(),
		Default: updates.Settings{Enabled: cfg.Enabled, Prerelease: cfg.Prerelease, IntervalHours: cfg.IntervalHours},
		Folder:  a.cfg.UpdatesDir(), CacheDir: a.cfg.UpdatesCacheDir(),
		BaseURL: cfg.BaseURL, Guard: podcasts.Guard{AllowHosts: cfg.AllowHosts}})
	if err != nil {
		return nil, fmt.Errorf("updates: %w", err)
	}
	if cfg.BaseURL != "" || len(cfg.AllowHosts) > 0 {
		a.log.Warn("updates.base_url or allow_hosts is set; for development only", "base_url", cfg.BaseURL, "hosts", cfg.AllowHosts)
	}
	go u.Run(ctx)
	return u, nil
}

// installedBy is what VCRX's own packaging says about itself (the image, the
// Linux service, the Homebrew formula and the Synology project each set
// VCRX_INSTALL). It is never guessed from the machine.
func installedBy() string {
	v := os.Getenv("VCRX_INSTALL")
	if slices.Contains([]string{"docker", "synology", "linux", "homebrew"}, v) {
		return v
	}
	return ""
}
