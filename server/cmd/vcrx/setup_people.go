package main

import (
	"context"
	"log/slog"
	"path/filepath"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/federation"
	"github.com/pete-builds/vcrx-media-server/server/internal/household"
	"github.com/pete-builds/vcrx-media-server/server/internal/invites"
	"github.com/pete-builds/vcrx-media-server/server/internal/loans"
)

// setupPeople adds profiles, invited and paired devices, and lent tapes.
func (s *server) setupPeople() {
	// Profiles: PIN attempts have their own, stricter limiter (household.PIN*).
	s.api.Household = &household.Store{DB: s.db, AvatarDir: s.cfg.AvatarDir()}
	s.api.PINs, s.api.ProfilePicker = household.NewLimiter(household.PINWindow), s.cfg.AutoSignInPicker
	// Invited devices, and TVs pairing by QR code: ten pairing codes, ten
	// polls with an unknown code, and ten wrong codes typed by an admin, per
	// address per window.
	s.api.Invites, s.api.Pairings, s.api.PairLimiter = &invites.Store{DB: s.db}, &invites.Pairings{}, auth.NewLimiter(10, 15*time.Minute)
	// Lent tapes; their expiry is swept with the devices' every minute.
	s.api.Loans = &loans.Store{DB: s.db, Invites: s.api.Invites}
}

// setupFriends adds friends' servers.
func (s *server) setupFriends(ctx context.Context) {
	// Friends' servers: link with a server invite, stream from each other,
	// never copy (milestone 9, item 3).
	// Their tokens are sealed with a key file in the config folder, never in
	// the database, so the database backups carry no usable token.
	s.api.SetUpFederation(federation.Guard{AllowLoopback: s.cfg.PeerAllowLoopback}, filepath.Join(s.cfg.ConfigDir, federation.TokenKeyFile))
	checkPeerTokens(ctx, s.log, s.api.Peers)
	if s.cfg.PeerAllowLoopback {
		s.log.Warn("peer_allow_loopback is on: friends' servers may be linked on this machine's loopback address; for development only")
	}
}

// expireDevices closes, every minute, what expired devices and tapes still have
// open.
func (s *server) expireDevices(ctx context.Context) {
	go func() {
		t := time.NewTicker(time.Minute)
		defer t.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-t.C:
				s.api.CutExpiredDevices(ctx)
			}
		}
	}()
}

// warnNoUsers says how to create the first account when there is none.
func (s *server) warnNoUsers(ctx context.Context) {
	if users, err := s.auth.CountUsers(ctx); err == nil && users == 0 {
		s.log.Warn("no users yet: open the web app from this server's local network to create the admin. From a command line: " +
			"with Docker, `docker compose exec vcrx vcrx user add -username <name> -admin`; " +
			"with the Linux download, `sudo -u vcrx sh -c 'set -a; . /etc/vcrx/vcrx.env; /usr/local/bin/vcrx user add -username <name> -admin'`; " +
			"with Homebrew, `vcrx user add -username <name> -admin`")
	}
}

// checkPeerTokens seals any friend's server token stored before tokens were
// sealed, and names every link whose token this server cannot open. Neither
// stops the server: a token that could not be sealed still works, and a link
// that cannot be opened is kept and shown to the admin as unusable.
func checkPeerTokens(ctx context.Context, log *slog.Logger, peers *federation.Store) {
	n, err := peers.SealLegacy(ctx)
	if err != nil {
		log.Error("could not seal every friend's server token; those stay as they were and still work", "err", err)
	}
	if n > 0 {
		log.Info("sealed friends' server tokens stored before sealing", "count", n)
	}
	list, err := peers.List(ctx)
	if err != nil {
		log.Error("friends' servers", "err", err)
		return
	}
	for _, p := range list {
		if p.State == federation.StateTokenUnreadable {
			log.Error("friend's server link is unusable: its token cannot be read; restore the key file or unlink and link again",
				"peer", p.ID, "name", p.Name, "key", peers.Key.Path, "err", p.TokenErr)
		}
	}
}
