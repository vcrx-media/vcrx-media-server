// Command vcrx is VCRX Media Server. With no arguments it serves; the other
// subcommands manage the database, users and libraries, for use with
// `docker compose exec vcrx vcrx <command>`.
package main

import (
	"context"
	"database/sql"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"os"
	"strconv"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/config"
	"github.com/pete-builds/vcrx-media-server/server/internal/db"
)

// version is set at build time with -ldflags "-X main.version=...".
var version = "dev"

const usage = `vcrx: VCRX Media Server

Usage:
  vcrx [serve]                         run the server
  vcrx migrate                         back up the database, apply migrations, exit
  vcrx migrate-check -db PATH [-from LIVE]
                                       deploy.sh's dry run: copy LIVE to PATH
                                       (read-only, safe while it serves), migrate
                                       PATH, check it, exit non-zero on failure
  vcrx version                         print the version
  vcrx healthcheck                     exit 0 if the local server answers /healthz
  vcrx user add -username NAME [-admin] [-display-name NAME]
                                       create a user; the password is read from the
                                       terminal, or from stdin when piped
  vcrx user grant -username NAME -libraries Movies,TV
  vcrx user passwd -username NAME
  vcrx user list
  vcrx library add -name NAME -kind movie|show -path /media/Movies [-grouping folder|title_year]
  vcrx library list
  vcrx library scan -name NAME [-path sub/folder] [-force]
  vcrx metadata refresh [-all]         fetch posters and plots from TMDb now; -all
                                       re-checks items already done
  vcrx metadata status                 matched and unmatched counts, and why each
                                       unmatched title was skipped
  vcrx watch export [-library NAME] [-unplayed-days N]
                                       every movie and show with its files, size and
                                       who watched it when, one JSON object per line;
                                       -unplayed-days keeps titles nobody played in
                                       N days, never-played ones included
  vcrx markers detect -dry-run DIR     detect intros and credits in every season
                                       folder under DIR and print them; stores nothing

Settings come from VCRX_* environment variables and /config/vcrx.yaml; see
deploy/.env.example.
`

func main() {
	args := os.Args[1:]
	cmd := "serve"
	if len(args) > 0 {
		cmd, args = args[0], args[1:]
	}
	var err error
	switch cmd {
	case "serve":
		err = serve()
	case "migrate":
		err = migrateOnly()
	case "migrate-check":
		err = migrateCheck(args)
	case "version", "-version", "--version":
		fmt.Println(version)
	case "healthcheck":
		err = healthcheck()
	case "user":
		err = userCmd(args)
	case "library":
		err = libraryCmd(args)
	case "metadata":
		err = metadataCmd(args)
	case "markers":
		err = markersCmd(args)
	case "watch":
		err = watchCmd(args)
	case "help", "-h", "--help":
		fmt.Print(usage)
	default:
		var ok bool
		if ok, err = devCommand(cmd, args); !ok {
			fmt.Fprint(os.Stderr, usage)
			os.Exit(2)
		}
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "vcrx:", err)
		os.Exit(1)
	}
}

type app struct {
	cfg config.Config
	log *slog.Logger
	db  *sql.DB
}

func open(ctx context.Context) (*app, error) {
	cfg, err := config.Load()
	if err != nil {
		return nil, err
	}
	log := cfg.Logger()
	conn, err := db.Open(cfg.DBPath())
	if err != nil {
		return nil, err
	}
	if _, err := db.Migrate(ctx, conn, cfg.BackupDir(), log); err != nil {
		_ = conn.Close()
		return nil, err
	}
	return &app{cfg: cfg, log: log, db: conn}, nil
}

// healthcheck is the container HEALTHCHECK: the image has no curl.
func healthcheck() error {
	cfg, err := config.Load()
	if err != nil {
		return err
	}
	host := cfg.Bind
	if host == "" || host == "0.0.0.0" || host == "::" {
		host = "127.0.0.1"
	}
	client := &http.Client{Timeout: 4 * time.Second}
	resp, err := client.Get("http://" + net.JoinHostPort(host, strconv.Itoa(cfg.Port)) + "/healthz")
	if err != nil {
		return err
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("healthz returned %d", resp.StatusCode)
	}
	return nil
}
