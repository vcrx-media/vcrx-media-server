package main

import (
	"context"
	"database/sql"
	"log/slog"
	"path/filepath"
	"sync/atomic"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/db"
)

// nightlyBackups is how many daily database snapshots are kept in /config/backups.
const nightlyBackups = 7

// newestNightly is when dir's newest nightly backup was taken, by its name, or
// the zero time when there is none. Only names db.BackupTime knows count.
func newestNightly(dir string) time.Time {
	var newest time.Time
	// The pattern is fixed, so the only error Glob has cannot happen.
	matches, _ := filepath.Glob(filepath.Join(dir, "vcrx-nightly-*.db"))
	for _, m := range matches {
		if at, ok := db.BackupTime(m, "nightly"); ok && at.After(newest) {
			newest = at
		}
	}
	return newest
}

// nightlyDue reports whether dir lacks a nightly backup from now's UTC date
// (or a later one).
func nightlyDue(dir string, now time.Time) bool {
	return newestNightly(dir).Format("20060102") < now.UTC().Format("20060102")
}

const (
	// A day's backup is taken within an hour of the UTC date changing, so a
	// newest one older than this means a day was missed.
	nightlyOverdue = 26 * time.Hour
	// A server just started has not had its turn yet: the first try is ten
	// minutes in, then hourly.
	nightlyGrace = time.Hour
	// A backup dated further ahead than this was taken, or is being read,
	// with a wrong clock. No new one is taken until that date has passed.
	nightlyAhead = 24 * time.Hour
)

// nightlyBackup takes the daily database backup and remembers whether the last
// try failed, for /readyz.
type nightlyBackup struct {
	dir     string
	started time.Time
	failure atomic.Pointer[string]
}

// state is "ok", or why the operator should look at the backups.
func (b *nightlyBackup) state(now time.Time) string {
	if f := b.failure.Load(); f != nil {
		return "failed: " + *f
	}
	at := newestNightly(b.dir)
	switch {
	case at.Sub(now) > nightlyAhead:
		return "future: the newest nightly backup is dated " + at.Format("2006-01-02 15:04 UTC") +
			", so no new one is taken; check the server's clock"
	case now.Sub(b.started) < nightlyGrace:
		return "ok"
	case at.IsZero():
		return "overdue: there is no nightly backup"
	case now.Sub(at) > nightlyOverdue:
		return "overdue: the newest nightly backup is from " + at.Format("2006-01-02 15:04 UTC")
	}
	return "ok"
}

// maybe takes today's backup if there is none yet.
func (b *nightlyBackup) maybe(ctx context.Context, log *slog.Logger, conn *sql.DB, now time.Time) {
	if !nightlyDue(b.dir, now) {
		return
	}
	path, err := db.Backup(ctx, conn, b.dir, "nightly")
	if err != nil {
		msg := err.Error()
		b.failure.Store(&msg)
		log.Warn("nightly database backup failed", "err", err)
		return
	}
	b.failure.Store(nil)
	removed, err := db.Prune(b.dir, "nightly", nightlyBackups)
	if err != nil {
		log.Warn("pruning old database backups failed", "err", err)
	}
	log.Info("database backed up", "path", path, "pruned", removed)
}
