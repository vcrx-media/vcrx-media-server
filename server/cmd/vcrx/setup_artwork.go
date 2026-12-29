package main

import (
	"context"
	"database/sql"
	"io/fs"
	"strings"

	"github.com/pete-builds/vcrx-media-server/server/internal/admin"
	"github.com/pete-builds/vcrx-media-server/server/internal/artwork"
	"github.com/pete-builds/vcrx-media-server/server/internal/config"
	"github.com/pete-builds/vcrx-media-server/server/internal/overlay"
	"github.com/pete-builds/vcrx-media-server/server/web"
)

// setupArtwork makes the poster and backdrop renderer, with poster overlays.
func (s *server) setupArtwork(ctx context.Context) {
	cfg, log := s.cfg, s.log
	s.art = artwork.New(s.db, cfg.ArtworkCacheDir(), cfg.FFmpegPath)
	s.art.MetadataDir = cfg.MetadataDir()
	if ov, n, err := overlays(ctx, s.admin, cfg.Libraries, s.db); err != nil {
		log.Error("overlays off", "err", err)
	} else if n > 0 {
		s.art.Overlays = ov
		log.Info("poster overlays on", "libraries", n)
	}
}

// overlays builds the poster overlay service from the libraries in vcrx.yaml
// that list overlays, matched to their database ids by name.
func overlays(ctx context.Context, adm *admin.Admin, specs []config.LibrarySpec, conn *sql.DB) (*overlay.Service, int, error) {
	byName := map[string][]overlay.Spec{}
	for _, l := range specs {
		if len(l.Overlays) > 0 {
			byName[strings.ToLower(l.Name)] = l.Overlays
		}
	}
	if len(byName) == 0 {
		return nil, 0, nil
	}
	libs, err := adm.Libraries(ctx)
	if err != nil {
		return nil, 0, err
	}
	fontBytes, err := fs.ReadFile(web.Static, "static/fonts/rajdhani_bold.ttf")
	if err != nil {
		return nil, 0, err
	}
	ov := &overlay.Service{DB: conn, Specs: map[int64][]overlay.Spec{}, Font: fontBytes}
	for _, l := range libs {
		// Overlays are listed under the name vcrx.yaml uses, which a rename in
		// Settings does not change.
		declared := l.ConfigName
		if declared == "" {
			declared = l.Name
		}
		if sp := byName[strings.ToLower(declared)]; sp != nil {
			ov.Specs[l.ID] = sp
		}
	}
	return ov, len(ov.Specs), nil
}
