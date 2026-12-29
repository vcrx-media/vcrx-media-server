package main

import (
	"context"
	"path/filepath"

	"github.com/pete-builds/vcrx-media-server/server/internal/api"
	"github.com/pete-builds/vcrx-media-server/server/internal/audiobook"
	"github.com/pete-builds/vcrx-media-server/server/internal/music"
)

// setupMusic adds the music and audiobook libraries.
func (s *server) setupMusic(ctx context.Context) {
	// Music libraries: listings, covers, and tracks played directly or
	// converted to AAC or Opus through the same ffmpeg as video.
	if err := s.remux.DetectAudio(ctx); err != nil {
		s.log.Warn("could not ask ffmpeg about libopus; music converts to AAC only", "err", err)
	}
	mcat := &music.Catalog{DB: s.db}
	s.api.Music = &api.Music{Catalog: mcat, Player: &music.Player{DB: s.db, Catalog: mcat, Remux: s.remux},
		Covers: &music.Covers{Catalog: mcat, FFmpeg: s.cfg.FFmpegPath, CacheDir: filepath.Join(s.cfg.ArtworkCacheDir(), "music")}}
	// Audiobook libraries: the same decisions, conversion and cover renderer.
	s.books = &audiobook.Catalog{DB: s.db}
	s.api.Audiobooks = &api.Audiobooks{Catalog: s.books, Player: &audiobook.Player{DB: s.db, Catalog: s.books, Remux: s.remux},
		Covers: &music.Covers{Catalog: mcat, FFmpeg: s.cfg.FFmpegPath, CacheDir: filepath.Join(s.cfg.ArtworkCacheDir(), "audiobooks")}}
}
