package main

import (
	"context"
	"errors"
	"log/slog"
	"net"
	"net/http"
	"net/netip"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/admin"
	"github.com/pete-builds/vcrx-media-server/server/internal/api"
	"github.com/pete-builds/vcrx-media-server/server/internal/artwork"
	"github.com/pete-builds/vcrx-media-server/server/internal/audiobook"
	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/catalog"
	"github.com/pete-builds/vcrx-media-server/server/internal/collections"
	"github.com/pete-builds/vcrx-media-server/server/internal/db"
	"github.com/pete-builds/vcrx-media-server/server/internal/library"
	"github.com/pete-builds/vcrx-media-server/server/internal/live"
	"github.com/pete-builds/vcrx-media-server/server/internal/markers"
	"github.com/pete-builds/vcrx-media-server/server/internal/notify"
	"github.com/pete-builds/vcrx-media-server/server/internal/playback"
	"github.com/pete-builds/vcrx-media-server/server/internal/remux"
	"github.com/pete-builds/vcrx-media-server/server/internal/subsearch"
)

// server is what serve builds up step by step. A setup step reads what earlier
// steps made and fills in its own part.
type server struct {
	*app
	admin   *admin.Admin
	auth    *auth.Store
	catalog *catalog.Catalog
	scanner *library.Scanner
	scans   *library.Manager

	remux    *remux.Service
	playback *playback.Service
	hardware *remux.HardwareStatus
	hls      *remux.HLS // may be nil: see playback.CanHLS

	hooks       *notify.Webhooks
	subs        *subsearch.Service
	proxies     []netip.Prefix
	trustedNets []netip.Prefix
	art         *artwork.Service
	smart       *collections.SmartBuilder
	markerHours markers.Hours
	markerJob   *markers.Job // nil when detection is off
	books       *audiobook.Catalog
	liveSources *live.Refresher
	backups     *nightlyBackup

	api *api.Server
}

// serve runs the server until a signal. The order of the steps matters: later
// ones use what earlier ones made, wrap the scanner's callbacks, and log.
//
// A new feature adds a setup method in a setup_<feature>.go of its own and one
// line under "Features" below. What it must stop on the way out is a defer
// here, next to that line.
func serve() error {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	a, err := open(ctx)
	if err != nil {
		return err
	}
	defer func() { _ = a.db.Close() }()
	s := &server{app: a}
	if err := s.setupLibraries(ctx); err != nil {
		return err
	}
	s.setupScans(ctx)
	if err := s.setupPlayback(ctx); err != nil {
		return err
	}
	if s.playback.CanHLS {
		defer s.hls.Close()
	}
	s.setupWebhooks()
	s.setupSubtitles(ctx)
	if err := s.setupNetworks(); err != nil {
		return err
	}
	s.setupArtwork(ctx)
	s.setupCollections(ctx)
	s.setupMarkers(ctx)
	if err := s.setupAPI(ctx); err != nil {
		return err
	}

	// Features: each one fills in its own part of s.api.
	s.setupMusic(ctx)
	s.setupNewsletter(ctx)
	if err := s.setupIPTV(ctx); err != nil {
		return err
	}
	s.setupPodcasts(ctx)
	s.setupLiveMusicArchive()
	s.setupDLNA(ctx)
	// On the way out, TVs are told the server has gone (ssdp:byebye).
	defer s.api.DLNA.Stop()
	s.setupMDNS(ctx)
	// On the way out, the apps' caches are told the server has gone.
	defer s.api.MDNS.Stop()
	s.setupDLNAUpdates()
	s.setupPeople()
	s.setupFriends(ctx)
	if err := s.setupUpdates(ctx); err != nil {
		return err
	}
	s.setupRemote()

	s.expireDevices(ctx)
	s.warnNoUsers(ctx)
	if s.cfg.ScanOnStartup {
		go s.scans.Schedule(ctx)
	}
	go housekeeping(ctx, s.log, s.playback, s.auth, s.db, s.backups,
		s.art.Prune, s.api.Music.Covers.Prune, s.api.Audiobooks.Covers.Prune, s.liveSources.PruneLogos)
	s.setupMetadata(ctx)
	s.setupArr()

	return s.listen(ctx)
}

// setupLibraries applies the libraries in vcrx.yaml and closes the scans the last
// process left open.
func (s *server) setupLibraries(ctx context.Context) error {
	cfg, log := s.cfg, s.log
	log.Info("starting", "version", version, "addr", cfg.Addr(), "config", cfg.ConfigDir, "cache", cfg.CacheDir,
		"media_roots", cfg.MediaRoots, "schema", db.LatestVersion())

	s.admin = &admin.Admin{DB: s.db, MediaRoots: cfg.MediaRoots}
	if err := s.admin.SyncConfigLibraries(ctx, cfg.Libraries); err != nil {
		// A bad library entry should not stop the server from serving the others.
		log.Error("vcrx.yaml libraries", "err", err)
	}
	// A scan cannot survive a restart; close out any the last process left
	// open. A run whose library lock is still held is a live scan in another
	// process (vcrx library scan beside the server) and is left alone.
	_, err := library.AbortOrphanedRuns(ctx, s.db, cfg.ConfigDir, time.Now())
	return err
}

// listen answers requests until ctx ends, then shuts down in stages.
func (s *server) listen(ctx context.Context) error {
	hs := s.api.HTTPServer(s.cfg.Addr())
	// Requests run on a context shutdown can cancel: a stream (and the ffmpeg
	// it runs) never finishes by itself. It keeps ctx's values, not its end,
	// so a signal does not cut off requests before their grace period.
	reqCtx, cancelRequests := context.WithCancel(context.WithoutCancel(ctx))
	defer cancelRequests()
	hs.BaseContext = func(net.Listener) context.Context { return reqCtx }
	errc := make(chan error, 1)
	go func() { errc <- hs.ListenAndServe() }()
	s.log.Info("listening", "addr", s.cfg.Addr())
	select {
	case err := <-errc:
		if !errors.Is(err, http.ErrServerClosed) {
			return err
		}
	case <-ctx.Done():
	}
	s.log.Info("shutting down")
	return shutdown(s.log, hs, cancelRequests, s.scans, requestGrace, scanGrace)
}

// The shutdown budget, inside compose's 15 s stop_grace_period: requests get
// requestGrace to finish, then the scans get scanGrace of their own to stop
// at a safe point and close their runs before the database closes.
const (
	requestGrace = 5 * time.Second
	scanGrace    = 8 * time.Second
)

// shutdown stops serving in stages, each with its own deadline, so a stream
// that would never finish cannot use up the time the scans need. Requests
// still open after requestGrace (streams) are cancelled and their
// connections closed.
func shutdown(log *slog.Logger, hs *http.Server, cancelRequests context.CancelFunc,
	scans interface{ Shutdown(context.Context) error }, requestGrace, scanGrace time.Duration) error {
	rctx, cancel := context.WithTimeout(context.Background(), requestGrace)
	herr := hs.Shutdown(rctx)
	cancel()
	if herr != nil {
		log.Info("stopping requests still open after the grace period, such as streams", "err", herr)
		cancelRequests()
		herr = hs.Close()
	}
	sctx, cancel := context.WithTimeout(context.Background(), scanGrace)
	defer cancel()
	if err := scans.Shutdown(sctx); err != nil {
		log.Warn("scans did not stop cleanly", "err", err)
	}
	return herr
}
