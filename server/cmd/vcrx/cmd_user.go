package main

import (
	"bufio"
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"io/fs"
	"os"
	"strings"
	"text/tabwriter"

	"golang.org/x/term"

	"github.com/pete-builds/vcrx-media-server/server/internal/admin"
	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/config"
)

func readPassword(prompt string) (string, error) {
	if term.IsTerminal(int(os.Stdin.Fd())) {
		fmt.Fprint(os.Stderr, prompt)
		b, err := term.ReadPassword(int(os.Stdin.Fd()))
		fmt.Fprintln(os.Stderr)
		if err != nil {
			return "", err
		}
		fmt.Fprint(os.Stderr, "Again: ")
		b2, err := term.ReadPassword(int(os.Stdin.Fd()))
		fmt.Fprintln(os.Stderr)
		if err != nil {
			return "", err
		}
		if string(b) != string(b2) {
			return "", errors.New("passwords do not match")
		}
		return string(b), nil
	}
	line, err := bufio.NewReader(os.Stdin).ReadString('\n')
	if err != nil && !errors.Is(err, io.EOF) {
		return "", err
	}
	line = strings.TrimRight(line, "\r\n")
	if line == "" {
		// The usual cause is a command run without a terminal (ssh without -t,
		// docker compose exec -T), which hands the CLI an empty stdin.
		return "", errors.New("no password received: run this in an interactive terminal (ssh -t, docker compose exec without -T), or pipe the password on stdin")
	}
	return line, nil
}

func userCmd(args []string) error {
	if len(args) == 0 {
		return errors.New("user: want add, grant, passwd or list")
	}
	sub, args := args[0], args[1:]
	flags := flag.NewFlagSet("user "+sub, flag.ContinueOnError)
	username := flags.String("username", "", "username")
	isAdmin := flags.Bool("admin", false, "make the user an admin")
	displayName := flags.String("display-name", "", "display name")
	libs := flags.String("libraries", "", "comma separated library names")
	if err := flags.Parse(args); err != nil {
		return err
	}
	ctx := context.Background()
	// Accounts belong to a server that has run. Without this, a command that
	// missed the server's settings makes a second database and reports success.
	cfg, err := config.Load()
	if err != nil {
		return err
	}
	if _, err := os.Stat(cfg.DBPath()); errors.Is(err, fs.ErrNotExist) {
		return fmt.Errorf("user: no database at %s. Start the server first, and run this with the server's settings "+
			"(VCRX_CONFIG_DIR; with the Linux download they are in /etc/vcrx/vcrx.env)", cfg.DBPath())
	}
	a, err := open(ctx)
	if err != nil {
		return err
	}
	defer func() { _ = a.db.Close() }()
	store := &auth.Store{DB: a.db, TTL: a.cfg.SessionTTL}
	adm := &admin.Admin{DB: a.db, MediaRoots: a.cfg.MediaRoots}
	switch sub {
	case "add":
		pw, err := readPassword("Password for " + *username + ": ")
		if err != nil {
			return err
		}
		u, err := store.CreateUser(ctx, *username, pw, *displayName, *isAdmin)
		if err != nil {
			return err
		}
		role := "user"
		if u.IsAdmin {
			role = "admin (sees every library)"
		}
		fmt.Printf("created %s %q (id %d)\n", role, u.Username, u.ID)
		if !u.IsAdmin {
			fmt.Println("grant libraries with: vcrx user grant -username " + u.Username + " -libraries Movies,TV")
		}
	case "passwd":
		u, _, err := store.UserByName(ctx, *username)
		if err != nil {
			return fmt.Errorf("user %q: %w", *username, err)
		}
		pw, err := readPassword("New password for " + u.Username + ": ")
		if err != nil {
			return err
		}
		if err := store.SetPassword(ctx, u.ID, pw); err != nil {
			return err
		}
		fmt.Println("password changed; every device was signed out")
	case "grant":
		u, _, err := store.UserByName(ctx, *username)
		if err != nil {
			return fmt.Errorf("user %q: %w", *username, err)
		}
		all, err := adm.Libraries(ctx)
		if err != nil {
			return err
		}
		var ids []int64
		for _, name := range strings.Split(*libs, ",") {
			name = strings.TrimSpace(name)
			if name == "" {
				continue
			}
			found := false
			for _, l := range all {
				if strings.EqualFold(l.Name, name) {
					ids, found = append(ids, l.ID), true
				}
			}
			if !found {
				return fmt.Errorf("no library named %q", name)
			}
		}
		if err := adm.SetGrants(ctx, u.ID, ids); err != nil {
			return err
		}
		fmt.Printf("%s may now see %d libraries\n", u.Username, len(ids))
	case "list":
		users, err := adm.Users(ctx)
		if err != nil {
			return err
		}
		tw := tabwriter.NewWriter(os.Stdout, 0, 2, 2, ' ', 0)
		_, _ = fmt.Fprintln(tw, "ID\tUSERNAME\tADMIN\tLIBRARIES")
		for _, u := range users {
			_, _ = fmt.Fprintf(tw, "%d\t%s\t%v\t%v\n", u.ID, u.Username, u.IsAdmin, u.LibraryIDs)
		}
		return tw.Flush()
	default:
		return fmt.Errorf("user: unknown command %q", sub)
	}
	return nil
}
