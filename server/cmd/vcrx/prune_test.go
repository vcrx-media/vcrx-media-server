package main

import (
	"context"
	"io"
	"log/slog"
	"path/filepath"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/db"
	"github.com/pete-builds/vcrx-media-server/server/internal/playback"
)

func TestHousekeepingRunsEveryPrune(t *testing.T) {
	dir := t.TempDir()
	log := slog.New(slog.NewTextHandler(io.Discard, nil))
	synctest.Test(t, func(t *testing.T) {
		ctx, cancel := context.WithCancel(context.Background())
		conn, err := db.Open(filepath.Join(dir, "vcrx.db"))
		if err != nil {
			t.Fatal(err)
		}
		defer func() { _ = conn.Close() }()
		if _, err := db.Migrate(ctx, conn, "", log); err != nil {
			t.Fatal(err)
		}
		var first, second atomic.Int32
		done := make(chan struct{})
		go func() {
			defer close(done)
			housekeeping(ctx, log, &playback.Service{DB: conn}, &auth.Store{DB: conn}, conn,
				&nightlyBackup{dir: filepath.Join(dir, "backups"), started: time.Now()},
				func(context.Context) error { first.Add(1); return io.ErrUnexpectedEOF },
				func(context.Context) error { second.Add(1); return nil })
		}()
		// Once after twenty minutes, then a day later; one that fails does not
		// stop the next.
		for _, step := range []struct {
			sleep time.Duration
			want  int32
		}{{21 * time.Minute, 1}, {24 * time.Hour, 2}} {
			time.Sleep(step.sleep)
			synctest.Wait()
			if a, b := first.Load(), second.Load(); a != step.want || b != step.want {
				t.Errorf("after %s: prunes ran %d and %d times, want %d each", step.sleep, a, b, step.want)
			}
		}
		cancel()
		<-done
	})
}
