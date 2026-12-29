package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"log/slog"
	"os"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/config"
	"github.com/pete-builds/vcrx-media-server/server/internal/db"
)

func migrateOnly() error {
	ctx := context.Background()
	cfg, err := config.Load()
	if err != nil {
		return err
	}
	log := cfg.Logger()
	conn, err := db.Open(cfg.DBPath())
	if err != nil {
		return err
	}
	defer func() { _ = conn.Close() }()
	before, err := db.CurrentVersion(ctx, conn)
	if err != nil {
		return err
	}
	n, err := db.Migrate(ctx, conn, cfg.BackupDir(), log)
	if err != nil {
		return err
	}
	fmt.Printf("schema version %d -> %d (%d applied)\n", before, before+n, n)
	return nil
}

// migrateCheck is the dry run deploy.sh runs in the new image before it
// replaces the live container: the new binary's migrations on a copy of the
// live database, so one that fails on real data stops the deploy while the
// old server keeps running. It needs no config, only the two paths.
func migrateCheck(args []string) error {
	flags := flag.NewFlagSet("migrate-check", flag.ContinueOnError)
	path := flags.String("db", "", "the database to migrate: a throwaway copy, changed in place")
	from := flags.String("from", "", "first copy this database to -db (read-only, safe while its server runs)")
	if err := flags.Parse(args); err != nil {
		return err
	}
	if *path == "" || flags.NArg() > 0 {
		return errors.New("usage: vcrx migrate-check -db PATH [-from LIVE]")
	}
	ctx := context.Background()
	if *from != "" {
		start := time.Now()
		if err := db.Snapshot(ctx, *from, *path); err != nil {
			return err
		}
		fmt.Printf("copied %s in %s\n", *from, time.Since(start).Round(time.Millisecond))
	}
	start := time.Now()
	before, after, err := db.CheckMigrations(ctx, *path, slog.New(slog.NewTextHandler(os.Stderr, nil)))
	if err != nil {
		return fmt.Errorf("the dry run failed at schema version %d (this binary knows %d): %w", after, db.LatestVersion(), err)
	}
	fmt.Printf("schema version %d -> %d in %s: migrations, integrity_check and foreign_key_check passed\n",
		before, after, time.Since(start).Round(time.Millisecond))
	return nil
}
