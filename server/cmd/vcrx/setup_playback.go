package main

import (
	"context"
	"log/slog"

	"github.com/pete-builds/vcrx-media-server/server/internal/catalog"
	"github.com/pete-builds/vcrx-media-server/server/internal/playback"
	"github.com/pete-builds/vcrx-media-server/server/internal/remux"
)

// setupPlayback makes the catalog and everything that turns a file into a
// stream: the playback decisions, ffmpeg conversion, the graphics device and
// HLS. serve closes s.hls when s.playback.CanHLS is set.
func (s *server) setupPlayback(ctx context.Context) error {
	cfg, log := s.cfg, s.log
	seasons, err := catalog.LoadSeasons(cfg.ConfigDir)
	if err != nil {
		return err
	}
	s.catalog = &catalog.Catalog{DB: s.db, Seasons: seasons, Today: devHomeDate(log), TrailersYouTube: cfg.YouTubeTrailers()}
	// Converted streams that copy the video convert at most the audio, a small
	// fraction of a core each; four at once is well within nix1's budget.
	// Video transcodes cost whole cores and have their own, smaller limit.
	s.remux = remux.New(cfg.FFmpegPath, cfg.FFprobePath, 4, log.With("component", "remux"))
	s.remux.SetMaxTranscodes(cfg.MaxTranscodes)
	s.remux.SetMaxTranscodeHeight(cfg.MaxTranscodeHeight)
	s.playback = &playback.Service{DB: s.db, Catalog: s.catalog, CanRemux: true, CanTranscode: canTranscode(ctx, s.remux, cfg.MaxTranscodes, log)}
	s.hardware = probeHardware(ctx, s.remux, cfg.TranscodeDevice, s.playback.CanTranscode, log)
	// Safari plays converted streams only as HLS, written to disk per session
	// under the same slot limits.
	s.hls, err = remux.NewHLS(s.remux, cfg.HLSDir(), log.With("component", "hls"))
	if err != nil {
		log.Error("HLS streams are off, so Safari cannot play files that need converting", "err", err)
	} else {
		s.playback.CanHLS = true
		go s.hls.Run(ctx)
	}
	return nil
}

// canTranscode reports whether video transcoding is on: allowed by the
// config and possible with this ffmpeg, which needs libx264. It logs which.
func canTranscode(ctx context.Context, rmx *remux.Service, limit int, log *slog.Logger) bool {
	if limit == 0 {
		log.Info("video transcoding is off (max_transcodes is 0): clients that cannot decode a file's video are refused")
		return false
	}
	f, err := rmx.Detect(ctx)
	switch {
	case err != nil:
		log.Error("video transcoding is off: cannot ask ffmpeg for its encoders", "ffmpeg", rmx.FFmpeg, "err", err)
		return false
	case !f.X264:
		log.Warn("video transcoding is off: this ffmpeg has no libx264 encoder", "ffmpeg", rmx.FFmpeg)
		return false
	case !f.ToneMap:
		log.Info("video transcoding is on, without HDR tone mapping: this ffmpeg has no zscale filter, so HDR sent to an SDR browser looks washed out",
			"max_transcodes", limit)
	default:
		log.Info("video transcoding is on, with HDR tone mapping", "max_transcodes", limit)
	}
	return true
}

// probeHardware tries the configured graphics device and logs once whether it
// converts video. It returns nil when none is configured. The CPU does the work
// whenever the device cannot, so nothing here stops the server.
func probeHardware(ctx context.Context, rmx *remux.Service, device string, canTranscode bool, log *slog.Logger) *remux.HardwareStatus {
	if device == "" {
		return nil
	}
	st := remux.HardwareStatus{Device: device, Reason: "video transcoding is off"}
	if canTranscode {
		st = rmx.ProbeHardware(ctx, device)
	}
	if st.Active {
		log.Info("video is converted on the graphics chip; HDR and split-screen IPTV stay on the processor", "device", device)
	} else {
		log.Warn("the graphics chip is not used; video is converted on the processor", "device", device, "reason", st.Reason)
	}
	return &st
}
