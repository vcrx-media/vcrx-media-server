package main

import (
	"context"
	"database/sql"
	"log/slog"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/playback"
)

func housekeeping(ctx context.Context, log *slog.Logger, pb *playback.Service, as *auth.Store, conn *sql.DB, backups *nightlyBackup, prunes ...func(context.Context) error) {
	t := time.NewTicker(time.Minute)
	defer t.Stop()
	for i := 0; ; i++ {
		if n, err := pb.SweepStale(ctx); err != nil {
			log.Warn("sweep stale playback sessions", "err", err)
		} else if n > 0 {
			log.Info("closed stale playback sessions", "count", n)
		}
		if i%60 == 0 {
			if _, err := as.PurgeExpired(ctx); err != nil {
				log.Warn("purge expired sessions", "err", err)
			}
		}
		// Ten minutes after start, then hourly, take the day's snapshot of the
		// database (watch history, resume points, matches) if there is none
		// yet, keeping a week. Going by the date rather than uptime means
		// restarts neither stack copies from one day nor skip days.
		if i%60 == 10 {
			backups.maybe(ctx, log, conn, time.Now())
		}
		// Twenty minutes after start, then daily, delete cached pictures
		// nothing names any more.
		if i%(24*60) == 20 {
			for _, prune := range prunes {
				if err := prune(ctx); err != nil {
					log.Warn("pruning cached pictures", "err", err)
				}
			}
		}
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
	}
}
