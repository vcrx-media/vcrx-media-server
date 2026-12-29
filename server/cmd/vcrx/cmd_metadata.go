package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"os"
	"os/signal"
	"syscall"
	"text/tabwriter"

	"github.com/pete-builds/vcrx-media-server/server/internal/collections"
	"github.com/pete-builds/vcrx-media-server/server/internal/enrich"
	"github.com/pete-builds/vcrx-media-server/server/internal/imdb"
	"github.com/pete-builds/vcrx-media-server/server/internal/library"
)

func metadataCmd(args []string) error {
	if len(args) == 0 {
		return errors.New("metadata: want refresh, status, imdb or collections")
	}
	sub, args := args[0], args[1:]
	fs := flag.NewFlagSet("metadata "+sub, flag.ContinueOnError)
	all := fs.Bool("all", false, "re-check every item, not only new and due ones")
	if err := fs.Parse(args); err != nil {
		return err
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	a, err := open(ctx)
	if err != nil {
		return err
	}
	defer func() { _ = a.db.Close() }()
	enr := newEnricher(a)
	switch sub {
	case "collections":
		res, err := collectionBuilder(a).Build(ctx)
		if err != nil {
			return err
		}
		fmt.Printf("collections: %d franchises, %d newly named, %d removed, %d waiting for a name\n", res.Collections, res.Named, res.Removed, res.Waiting)
		return printSmart(ctx, smartBuilder(a))
	case "imdb":
		res, err := (&imdb.Syncer{DB: a.db, Log: a.log}).Sync(ctx, true)
		if err != nil {
			return err
		}
		fmt.Printf("imdb: %d titles with an IMDb id, %d ratings written, %d removed\n", res.Wanted, res.Updated, res.Removed)
		return nil
	case "refresh":
		if a.cfg.TMDbAPIKey == "" {
			return errors.New("set VCRX_TMDB_API_KEY (or VCRX_TMDB_API_KEY_FILE) first")
		}
		if *all {
			if err := enr.ResetChecks(ctx); err != nil {
				return err
			}
		}
		st, err := enr.Drain(ctx)
		fmt.Printf("tmdb: %d matched, %d unmatched, %d errors, %d episodes filled\n", st.Matched, st.Unmatched, st.Errors, st.Episodes)
		if err == nil && enr.Trailers {
			var ts enrich.TrailerStats
			ts, err = enr.RefreshTrailers(ctx)
			fmt.Printf("trailers: %d found on YouTube, %d without one, %d lookups failed, %d passed over (no longer plays embedded)\n", ts.Found, ts.None, ts.Errors, ts.Skipped)
		}
		if st.Unmatched > 0 {
			fmt.Println("run `vcrx metadata status` to see what was skipped and why")
		}
		if err != nil {
			return err
		}
		rep, err := library.MergeByTMDb(ctx, a.db, 0)
		if rep.Merged > 0 {
			fmt.Printf("merged %d copies into titles with the same TMDb id\n", rep.Merged)
		}
		for _, why := range rep.Apart {
			fmt.Println("left apart:", why)
		}
		return err
	case "status":
		st, err := enr.Status(ctx)
		if err != nil {
			return err
		}
		tw := tabwriter.NewWriter(os.Stdout, 0, 2, 2, ' ', 0)
		_, _ = fmt.Fprintln(tw, "KIND\tMATCHED\tUNMATCHED\tERROR\tPENDING")
		for _, k := range []string{"movie", "show", "episode"} {
			_, _ = fmt.Fprintf(tw, "%s\t%d\t%d\t%d\t%d\n", k, st.Counts[k+" matched"], st.Counts[k+" unmatched"], st.Counts[k+" error"],
				st.Counts[k+" pending"])
		}
		if err := tw.Flush(); err != nil {
			return err
		}
		if len(st.Unmatched) > 0 {
			fmt.Println()
			tw = tabwriter.NewWriter(os.Stdout, 0, 2, 2, ' ', 0)
			_, _ = fmt.Fprintln(tw, "ID\tKIND\tTITLE\tYEAR\tWHY")
			for _, u := range st.Unmatched {
				_, _ = fmt.Fprintf(tw, "%d\t%s\t%s\t%d\t%s\n", u.ID, u.Kind, u.Title, u.Year, u.Reason)
			}
			return tw.Flush()
		}
		return nil
	default:
		return fmt.Errorf("metadata: unknown command %q", sub)
	}
}

// printSmart builds the smart collections once and says what happened, with
// every refused file and failed definition, so a typo is found at the shell.
func printSmart(ctx context.Context, b *collections.SmartBuilder) error {
	rep, err := b.Build(ctx)
	if err != nil {
		return err
	}
	if rep.Error != "" {
		fmt.Printf("smart collections: %s (nothing changed)\n", rep.Error)
	}
	for _, f := range rep.Files {
		if f.Error != "" {
			fmt.Printf("smart collections: refused %s\n", f.Error)
		}
	}
	failed := 0
	for _, c := range rep.Collections {
		if c.Error != "" {
			failed++
			fmt.Printf("smart collections: %s\n", c.Error)
		}
	}
	fmt.Printf("smart collections: %d from %d files, %d failed, labels +%d -%d, %d removed\n",
		len(rep.Collections), len(rep.Files), failed, rep.LabelsAdded, rep.LabelsRemoved, rep.Removed)
	return nil
}
