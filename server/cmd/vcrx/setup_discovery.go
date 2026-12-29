package main

import (
	"context"

	"github.com/pete-builds/vcrx-media-server/server/internal/artwork"
	"github.com/pete-builds/vcrx-media-server/server/internal/audiobook"
	"github.com/pete-builds/vcrx-media-server/server/internal/dlna"
	"github.com/pete-builds/vcrx-media-server/server/internal/library"
	"github.com/pete-builds/vcrx-media-server/server/internal/mdns"
	"github.com/pete-builds/vcrx-media-server/server/internal/music"
	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

// setupDLNA starts the DLNA server when an admin has turned it on. serve stops it.
func (s *server) setupDLNA(ctx context.Context) {
	// DLNA: off until an admin turns it on in Settings; then TVs and players
	// on the home network browse and play the libraries ticked there, on a
	// port of its own and never on the main one.
	s.api.DLNA = dlna.New(dlna.Options{DB: s.db, Log: s.log.With("component", "dlna"), ServerName: s.cfg.ServerName, Version: version,
		DefaultPort: s.cfg.DLNAPort(), MainPort: s.cfg.Port, Interfaces: s.cfg.DLNA.Interfaces,
		Art: dlnaArt{art: s.art, covers: s.api.Music.Covers, books: s.books, bookCovers: s.api.Audiobooks.Covers}})
	if err := s.api.DLNA.Start(ctx); err != nil {
		s.log.Error("DLNA settings", "err", err)
	}
}

// setupMDNS starts the advert that lets the apps find this server. serve stops it.
func (s *server) setupMDNS(ctx context.Context) {
	// mDNS: on by default (mdns.enabled), so a new TV or phone on the home
	// network lists this server and connects with one press; an admin turns
	// it off in Settings. It answers only for this server's own names.
	s.api.MDNS = mdns.New(mdns.Options{DB: s.db, Log: s.log.With("component", "mdns"), ServerName: s.cfg.ServerName, ServerID: s.api.ServerID,
		Version: version, Port: s.cfg.Port, Bind: s.cfg.Bind, Default: s.cfg.MDNSEnabled(), Interfaces: s.cfg.MDNS.Interfaces})
	if err := s.api.MDNS.Start(ctx); err != nil {
		s.log.Error("mDNS settings", "err", err)
	}
}

// setupDLNAUpdates tells DLNA about finished scans.
func (s *server) setupDLNAUpdates() {
	// A finished scan may have changed what DLNA lists; clients are told
	// through SystemUpdateID on their next Browse.
	finished := s.scanner.OnFinished
	s.scanner.OnFinished = func(lib library.Library, run library.Run) {
		if finished != nil {
			finished(lib, run)
		}
		s.api.DLNA.Changed()
	}
}

// dlnaArt renders DLNA's posters and covers through the same services as the
// web app. DLNA has already checked that the library is shared; there is no
// user, so the admin view is used (no overlays).
type dlnaArt struct {
	art        *artwork.Service
	covers     *music.Covers
	books      *audiobook.Catalog
	bookCovers *music.Covers
}

func (d dlnaArt) ItemPoster(ctx context.Context, id int64) (string, error) {
	return d.art.Get(ctx, policy.Policy{IsAdmin: true}, id, "poster", 500, false)
}

func (d dlnaArt) AlbumCover(ctx context.Context, id int64) (string, error) {
	return d.covers.AlbumCover(ctx, policy.Policy{IsAdmin: true}, id, 500)
}

func (d dlnaArt) BookCover(ctx context.Context, id int64) (string, error) {
	root, rel, err := d.books.CoverSource(ctx, policy.Policy{IsAdmin: true}, id)
	if err != nil {
		return "", err
	}
	return d.bookCovers.Render(ctx, root, rel, 500)
}
