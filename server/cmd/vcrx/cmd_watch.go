package main

import (
	"bufio"
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"strings"

	"github.com/pete-builds/vcrx-media-server/server/internal/activity"
	"github.com/pete-builds/vcrx-media-server/server/internal/admin"
)

func watchCmd(args []string) error {
	if len(args) == 0 || args[0] != "export" {
		return errors.New("watch: want export")
	}
	fs := flag.NewFlagSet("watch export", flag.ContinueOnError)
	name := fs.String("library", "", "only this library")
	days := fs.Int("unplayed-days", 0, "only titles nobody played in this many days, never-played ones included")
	if err := fs.Parse(args[1:]); err != nil {
		return err
	}
	if *days < 0 {
		return errors.New("watch export: -unplayed-days must be 0 or more")
	}
	ctx := context.Background()
	a, err := open(ctx)
	if err != nil {
		return err
	}
	defer func() { _ = a.db.Close() }()
	return watchExport(ctx, a.db, os.Stdout, *name, *days)
}

// watchExport writes the watch state export as JSON lines, the same rows as
// GET /api/v1/admin/watch/export.
func watchExport(ctx context.Context, conn *sql.DB, out io.Writer, library string, unplayedDays int) error {
	f := activity.ExportFilter{UnplayedDays: unplayedDays}
	if library != "" {
		libs, err := (&admin.Admin{DB: conn}).Libraries(ctx)
		if err != nil {
			return err
		}
		for _, l := range libs {
			if strings.EqualFold(l.Name, library) {
				f.LibraryID = l.ID
			}
		}
		if f.LibraryID == 0 {
			return fmt.Errorf("no library named %q", library)
		}
	}
	bw := bufio.NewWriter(out)
	enc := json.NewEncoder(bw)
	if err := (&activity.Service{DB: conn}).WatchExport(ctx, f, func(t activity.TitleWatch) error { return enc.Encode(t) }); err != nil {
		return err
	}
	return bw.Flush()
}
