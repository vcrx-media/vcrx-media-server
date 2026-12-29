package main

import (
	"context"
	"errors"
	"flag"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/config"
	"github.com/pete-builds/vcrx-media-server/server/internal/markers"
)

// markersCmd checks detection against a real library without touching the
// database: `vcrx markers detect -dry-run /media/TV/Some Show`.
func markersCmd(args []string) error {
	if len(args) == 0 || args[0] != "detect" {
		return errors.New("usage: vcrx markers detect -dry-run DIR")
	}
	fs := flag.NewFlagSet("markers detect", flag.ContinueOnError)
	dry := fs.Bool("dry-run", false, "print what detection finds; store nothing (required)")
	if err := fs.Parse(args[1:]); err != nil {
		return err
	}
	if !*dry || fs.NArg() != 1 {
		return errors.New("usage: vcrx markers detect -dry-run DIR (the server stores markers itself; this only prints)")
	}
	cfg, err := config.Load()
	if err != nil {
		return err
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	j := &markers.Job{Decoder: markers.Decoder{FFmpeg: cfg.FFmpegPath, FFprobe: cfg.FFprobePath}, Log: cfg.Logger(),
		IntroWindow: time.Duration(cfg.MarkerIntroMinutes) * time.Minute, CreditsWindow: time.Duration(cfg.MarkerCreditsMinutes) * time.Minute}
	return j.DryRun(ctx, fs.Arg(0), os.Stdout)
}
