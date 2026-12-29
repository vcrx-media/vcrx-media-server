package main

import (
	"context"
	"errors"

	"github.com/pete-builds/vcrx-media-server/server/internal/admin"
	"github.com/pete-builds/vcrx-media-server/server/internal/arr"
)

// setupArr lets Radarr and Sonarr start a scan of the folder they changed.
func (s *server) setupArr() {
	cfg, log := s.cfg, s.log
	if cfg.ArrWebhookToken != "" {
		s.api.ArrToken = cfg.ArrWebhookToken
		s.api.Arr = &arr.Dispatcher{
			Map: cfg.ArrPathMap, Log: log.With("component", "arr"),
			Libraries: func(ctx context.Context) ([]arr.Library, error) {
				libs, err := s.admin.Libraries(ctx)
				out := make([]arr.Library, 0, len(libs))
				for _, l := range libs {
					out = append(out, arr.Library{ID: l.ID, Kind: l.Kind, RootPath: l.RootPath})
				}
				return out, err
			},
			Scan: func(ctx context.Context, libraryID int64, sub string) (int64, error) {
				id, err := scanAdapter{s.scans}.StartScan(context.WithoutCancel(ctx), libraryID, sub, "webhook")
				if errors.Is(err, admin.ErrScanRunning) {
					return 0, arr.ErrBusy
				}
				return id, err
			},
		}
		log.Info("Radarr and Sonarr webhooks on", "path_maps", len(cfg.ArrPathMap))
	}
}
