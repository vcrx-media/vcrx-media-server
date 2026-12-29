package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"os"
	"strings"
	"text/tabwriter"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/admin"
	"github.com/pete-builds/vcrx-media-server/server/internal/library"
	"github.com/pete-builds/vcrx-media-server/server/internal/probe"
)

func libraryCmd(args []string) error {
	if len(args) == 0 {
		return errors.New("library: want add, list or scan")
	}
	sub, args := args[0], args[1:]
	fs := flag.NewFlagSet("library "+sub, flag.ContinueOnError)
	name := fs.String("name", "", "library name")
	kind := fs.String("kind", "", "movie, show or music")
	path := fs.String("path", "", "root path inside the container (add), or folder under the root (scan)")
	grouping := fs.String("grouping", "folder", "folder or title_year")
	force := fs.Bool("force", false, "scan even if most files appear to be missing")
	if err := fs.Parse(args); err != nil {
		return err
	}
	ctx := context.Background()
	a, err := open(ctx)
	if err != nil {
		return err
	}
	defer func() { _ = a.db.Close() }()
	adm := &admin.Admin{DB: a.db, MediaRoots: a.cfg.MediaRoots}
	switch sub {
	case "add":
		l, err := adm.CreateLibrary(ctx, admin.LibraryInput{Name: *name, Kind: *kind, RootPath: *path, Grouping: *grouping})
		if err != nil {
			return err
		}
		fmt.Printf("created %s library %q at %s (id %d); the running server scans it within a few minutes, or run: vcrx library scan -name %q\n",
			l.Kind, l.Name, l.RootPath, l.ID, l.Name)
	case "list":
		libs, err := adm.Libraries(ctx)
		if err != nil {
			return err
		}
		tw := tabwriter.NewWriter(os.Stdout, 0, 2, 2, ' ', 0)
		_, _ = fmt.Fprintln(tw, "ID\tNAME\tKIND\tROOT\tITEMS\tLAST SCAN")
		for _, l := range libs {
			last := "never"
			if l.LastScan != nil {
				last = fmt.Sprintf("%s %s (%d seen, %d added, %d failed, %d can't play)", l.LastScan.Status,
					time.UnixMilli(l.LastScan.StartedAt).Format(time.DateTime), l.LastScan.FilesSeen, l.LastScan.FilesAdded, l.LastScan.FilesFailed,
					l.LastScan.FilesUnplayable)
			}
			_, _ = fmt.Fprintf(tw, "%d\t%s\t%s\t%s\t%d\t%s\n", l.ID, l.Name, l.Kind, l.RootPath, l.ItemCount, last)
		}
		return tw.Flush()
	case "scan":
		libs, err := adm.Libraries(ctx)
		if err != nil {
			return err
		}
		var lib *admin.Library
		for i := range libs {
			if strings.EqualFold(libs[i].Name, *name) {
				lib = &libs[i]
			}
		}
		if lib == nil {
			return fmt.Errorf("no library named %q", *name)
		}
		if lib.LastScan != nil && lib.LastScan.Status == "running" {
			return fmt.Errorf("library %q is already being scanned (run %d)", lib.Name, lib.LastScan.ID)
		}
		scanner := &library.Scanner{DB: a.db, Prober: &probe.FFprobe{Path: a.cfg.FFprobePath}, Log: a.log, ProbeConcurrency: a.cfg.ProbeConcurrency,
			LockDir: a.cfg.ConfigDir}
		run, err := library.NewManager(scanner, a.log).RunNow(ctx, lib.ID, library.Options{Trigger: "cli", SubPath: *path, Force: *force})
		fmt.Printf("scan %d: %s, %d seen, %d added, %d changed, %d missing, %d failed, %d can't play\n", run.ID, run.Status, run.Seen,
			run.Added, run.Changed, run.Missing, run.Failed, len(run.Unplayable))
		if run.Error != "" {
			fmt.Println("error:", run.Error)
		}
		for _, u := range run.Unplayable {
			fmt.Printf("  can't play (%s): %s\n", u.Reason, u.Path)
		}
		return err
	default:
		return fmt.Errorf("library: unknown command %q", sub)
	}
	return nil
}
