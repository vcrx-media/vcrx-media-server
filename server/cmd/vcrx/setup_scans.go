package main

import (
	"context"
	"errors"

	"github.com/pete-builds/vcrx-media-server/server/internal/admin"
	"github.com/pete-builds/vcrx-media-server/server/internal/library"
	"github.com/pete-builds/vcrx-media-server/server/internal/probe"
)

// setupScans makes the scanner and the manager that runs one scan per library.
func (s *server) setupScans(ctx context.Context) {
	cfg, log := s.cfg, s.log
	prober := &probe.FFprobe{Path: cfg.FFprobePath}
	if v, err := prober.Version(ctx); err != nil {
		// Without ffprobe every file fails to probe; say so once, loudly.
		log.Error("ffprobe unavailable: files will be listed but not inspected", "path", cfg.FFprobePath, "err", err)
	} else {
		log.Info("ffprobe", "version", v)
	}
	s.scanner = &library.Scanner{DB: s.db, Prober: prober, Log: log.With("component", "scanner"), ProbeConcurrency: cfg.ProbeConcurrency,
		LockDir: cfg.ConfigDir}
	s.scans = library.NewManager(s.scanner, log.With("component", "scans"))
}

// scanAdapter lets the API start scans without depending on the library package.
type scanAdapter struct{ m *library.Manager }

func (a scanAdapter) StartScan(ctx context.Context, libraryID int64, subPath, trigger string) (int64, error) {
	id, err := a.m.Start(ctx, libraryID, library.Options{Trigger: trigger, SubPath: subPath})
	if errors.Is(err, library.ErrScanRunning) {
		return 0, admin.ErrScanRunning
	}
	return id, err
}
