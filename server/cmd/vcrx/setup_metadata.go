package main

import (
	"context"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/collections"
	"github.com/pete-builds/vcrx-media-server/server/internal/enrich"
	"github.com/pete-builds/vcrx-media-server/server/internal/homelists"
	"github.com/pete-builds/vcrx-media-server/server/internal/imdb"
	"github.com/pete-builds/vcrx-media-server/server/internal/library"
	"github.com/pete-builds/vcrx-media-server/server/internal/tmdb"
	"github.com/pete-builds/vcrx-media-server/server/internal/youtube"
)

// setupCollections starts the IMDb ratings sync and the franchise and smart
// collection builders.
func (s *server) setupCollections(ctx context.Context) {
	if s.cfg.IMDbRatings {
		go (&imdb.Syncer{DB: s.db, Log: s.log.With("component", "imdb")}).Run(ctx)
	}
	go collectionBuilder(s.app).Run(ctx, 30*time.Minute)
	s.smart = smartBuilder(s.app)
	s.scanner.OnFinished = func(library.Library, library.Run) { s.smart.Trigger() }
	go s.smart.Run(ctx, 15*time.Minute)
}

// setupMetadata starts TMDb enrichment and the TMDb rows on Home.
func (s *server) setupMetadata(ctx context.Context) {
	cfg, log := s.cfg, s.log
	if cfg.TMDbAPIKey != "" {
		enr := newEnricher(s.app)
		enr.Busy = s.scans.Running
		// Merge copies first, then rebuild: stamps are worked out on the
		// merged movie, not on a copy that is about to disappear.
		enr.AfterPass = func(ctx context.Context) {
			rep, err := library.MergeByTMDb(ctx, s.db, 0)
			if err != nil {
				log.Warn("merging copies with the same TMDb id", "err", err)
			}
			rep.Log(log)
			if rep.Merged > 0 {
				s.smart.Trigger()
			}
		}
		enr.Changed = s.smart.Trigger
		s.api.Metadata = enr
		go enr.Run(ctx, 2*time.Minute, 15*time.Minute)
	} else {
		log.Info("TMDb enrichment is off: set VCRX_TMDB_API_KEY for posters and plots")
	}
	switch {
	case cfg.TMDbHomeLists && cfg.TMDbAPIKey == "":
		log.Warn("tmdb_home_lists is on but there is no TMDb key, so Home has no TMDb rows")
	case cfg.TMDbHomeLists:
		lists := &homelists.Refresher{DB: s.db, TMDb: tmdb.New(cfg.TMDbAPIKey, cfg.TMDbLanguage), Log: log.With("component", "homelists")}
		go lists.Run(ctx, 6*time.Hour)
	}
	switch {
	case cfg.YouTubeTrailers():
		log.Info("YouTube trailers on: titles without a local trailer offer TMDb's official one")
	case cfg.TrailersYouTube:
		log.Warn("trailers_youtube is on but there is no TMDb key to look trailers up with; set VCRX_TMDB_API_KEY")
	}
}

func newEnricher(a *app) *enrich.Enricher {
	e := &enrich.Enricher{DB: a.db, TMDb: tmdb.New(a.cfg.TMDbAPIKey, a.cfg.TMDbLanguage), Dir: a.cfg.MetadataDir(),
		Country: a.cfg.TMDbCountry, Log: a.log.With("component", "tmdb"), Trailers: a.cfg.YouTubeTrailers()}
	if e.Trailers {
		e.Embeddable = youtube.New().Embeddable
	}
	return e
}

// collectionBuilder builds franchise collections; names come from TMDb when
// a key is set, and franchises wait for one otherwise.
func collectionBuilder(a *app) *collections.Builder {
	b := &collections.Builder{DB: a.db, Log: a.log.With("component", "collections")}
	if a.cfg.TMDbAPIKey != "" {
		client := tmdb.New(a.cfg.TMDbAPIKey, a.cfg.TMDbLanguage)
		b.Names = func(ctx context.Context, id int64) (string, error) {
			c, err := client.Collection(ctx, id)
			if err != nil {
				return "", err
			}
			return c.Name, nil
		}
	}
	return b
}

// smartBuilder builds the smart collections defined in YAML files.
func smartBuilder(a *app) *collections.SmartBuilder {
	return &collections.SmartBuilder{DB: a.db, Dir: a.cfg.SmartCollectionsDir(), Log: a.log.With("component", "smart-collections")}
}
