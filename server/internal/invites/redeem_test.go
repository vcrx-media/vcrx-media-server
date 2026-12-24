package invites

import (
	"context"
	"database/sql"
	"errors"
	"io"
	"log/slog"
	"path/filepath"
	"reflect"
	"slices"
	"sync"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/db"
	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

// clock is a time the test moves by hand.
type clock struct{ t time.Time }

func (c *clock) now() time.Time { return c.t }

func newStore(t *testing.T) (*Store, *clock) {
	t.Helper()
	conn, err := db.Open(filepath.Join(t.TempDir(), "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = conn.Close() })
	if _, err := db.Migrate(context.Background(), conn, "", slog.New(slog.NewTextHandler(io.Discard, nil))); err != nil {
		t.Fatal(err)
	}
	if _, err := conn.Exec(`INSERT INTO libraries (id, name, kind, root_path, created_at, updated_at) VALUES
		(1, 'Movies', 'movie', '/m', 0, 0), (2, 'Shows', 'show', '/s', 0, 0), (3, 'Private', 'movie', '/p', 0, 0)`); err != nil {
		t.Fatal(err)
	}
	c := &clock{time.Unix(1_800_000_000, 0)}
	return &Store{DB: conn, Now: c.now}, c
}

func (c *clock) scope(d time.Duration) Scope {
	return Scope{LibraryIDs: []int64{1, 2}, MaxResolution: "1080p", AllowTranscode: true, ExpiresAt: c.t.Add(d).UnixMilli()}
}

const day = 24 * time.Hour

// race redeems secret from n devices at once and returns those that got in.
func race(t *testing.T, n int, redeem func(auth.Device) (Device, error)) []Device {
	t.Helper()
	var wg sync.WaitGroup
	var mu sync.Mutex
	var in []Device
	start := make(chan struct{})
	for range n {
		wg.Go(func() {
			<-start
			d, err := redeem(auth.Device{Name: "Phone"})
			mu.Lock()
			defer mu.Unlock()
			if err == nil {
				in = append(in, d)
			} else if !errors.Is(err, ErrInvalid) {
				t.Errorf("redeem: %v", err)
			}
		})
	}
	close(start)
	wg.Wait()
	return in
}

// However many devices open the link at once, no more than MaxDevices get in,
// each as a principal of its own with the invite's scope and expiry.
func TestARaceNeverLetsInMoreThanTheInviteCovers(t *testing.T) {
	s, c := newStore(t)
	ctx := context.Background()
	for range 5 {
		minted, secret, err := s.Mint(ctx, "owner", "Mark", c.scope(30*day))
		if err != nil {
			t.Fatal(err)
		}
		in := race(t, 24, func(dev auth.Device) (Device, error) { return s.Redeem(ctx, secret, dev, "192.168.1.9") })
		if len(in) != 3 {
			t.Fatalf("%d devices got in, want 3", len(in))
		}
		users := map[int64]bool{}
		for _, d := range in {
			users[d.UserID] = true
			sc := d.Scope
			slices.Sort(sc.LibraryIDs)
			if !slices.Equal(sc.LibraryIDs, []int64{1, 2}) || sc.MaxResolution != "1080p" || !sc.AllowTranscode || sc.ExpiresAt != minted.Scope.ExpiresAt {
				t.Errorf("device %d has scope %+v, want the invite's %+v", d.ID, sc, minted.Scope)
			}
			if d.State != "active" || d.Name != "Mark" || d.CreatedBy == nil || *d.CreatedBy != "owner" || d.Peer {
				t.Errorf("device %d: %+v", d.ID, d)
			}
		}
		if len(users) != 3 {
			t.Errorf("%d principals for 3 devices", len(users))
		}
		got, err := s.Get(ctx, minted.ID)
		if err != nil || got.DevicesUsed != 3 || got.DevicesAllowed != 3 || got.InviteOpenUntil != nil {
			t.Errorf("the invite after the race: %+v %v, want 3 of 3 and closed", got, err)
		}
	}
	// The database itself refuses a fourth, whatever the code above it does.
	if _, err := s.DB.Exec(`UPDATE device_tokens SET devices_used = 4 WHERE invite_hash IS NOT NULL`); err == nil {
		t.Error("the table took a fourth device")
	}
}

// A server invite and a lent tape's invite (MintIn) still cover one.
func TestServerAndLoanInvitesStaySingleUse(t *testing.T) {
	s, c := newStore(t)
	ctx := context.Background()
	peer, peerSecret, err := s.MintPeer(ctx, "owner", "Mark's server", c.scope(30*day))
	if err != nil {
		t.Fatal(err)
	}
	tx, err := s.DB.BeginTx(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	loan, _, loanSecret, err := s.MintIn(ctx, tx, "owner", "Mark", c.scope(3*day))
	if err != nil {
		t.Fatal(err)
	}
	if err := tx.Commit(); err != nil {
		t.Fatal(err)
	}
	if in := race(t, 16, func(dev auth.Device) (Device, error) { return s.RedeemPeer(ctx, peerSecret, dev, "") }); len(in) != 1 || in[0].ID != peer.ID {
		t.Errorf("a server invite let in %d servers, want 1", len(in))
	}
	if in := race(t, 16, func(dev auth.Device) (Device, error) { return s.Redeem(ctx, loanSecret, dev, "") }); len(in) != 1 || in[0].ID != loan {
		t.Errorf("a loan's invite let in %d devices, want 1", len(in))
	}
	for _, id := range []int64{peer.ID, loan} {
		if d, err := s.Get(ctx, id); err != nil || d.DevicesUsed != 1 || d.DevicesAllowed != 1 || d.InviteOpenUntil != nil {
			t.Errorf("invite %d: %+v %v, want 1 of 1 and closed", id, d, err)
		}
	}
	// Coming back with the same link is for device invites only.
	if _, ok, err := s.Rejoin(ctx, loanSecret, loan); ok || err != nil {
		t.Errorf("the borrower opened its spent card again: %v %v", ok, err)
	}
}

// The window bounds joining and nothing else: a device that joined keeps its
// access until the invite's own expiry, which joining late does not move.
func TestInviteWindowLimitsJoiningNotAccess(t *testing.T) {
	s, c := newStore(t)
	ctx := context.Background()
	minted, secret, err := s.Mint(ctx, "owner", "Mark", c.scope(30*day))
	if err != nil {
		t.Fatal(err)
	}
	unopened, unopenedSecret, err := s.Mint(ctx, "owner", "Ann", c.scope(30*day))
	if err != nil {
		t.Fatal(err)
	}
	brief, briefSecret, err := s.Mint(ctx, "owner", "Kim", c.scope(day))
	if err != nil {
		t.Fatal(err)
	}
	opened := c.t
	if want := opened.Add(RedeemWindow).UnixMilli(); minted.State != "pending" || minted.DevicesUsed != 0 || minted.InviteOpenUntil == nil || *minted.InviteOpenUntil != want {
		t.Fatalf("minted: %+v, want pending, 0 used, open until %d", minted, want)
	}
	if brief.InviteOpenUntil == nil || *brief.InviteOpenUntil != brief.Scope.ExpiresAt {
		t.Errorf("a one day invite is open until %v, want its expiry", brief.InviteOpenUntil)
	}
	first, err := s.Redeem(ctx, secret, auth.Device{Name: "Phone"}, "")
	if err != nil || first.ID != minted.ID {
		t.Fatalf("the first device: %+v %v", first, err)
	}
	c.t = opened.Add(RedeemWindow - time.Second)
	late, err := s.Redeem(ctx, secret, auth.Device{Name: "Laptop"}, "")
	if err != nil {
		t.Fatalf("a second before the window ends: %v", err)
	}
	if late.Scope.ExpiresAt != minted.Scope.ExpiresAt {
		t.Errorf("the late device's access ends %d, want the invite's %d", late.Scope.ExpiresAt, minted.Scope.ExpiresAt)
	}
	if _, err := s.Redeem(ctx, briefSecret, auth.Device{}, ""); !errors.Is(err, ErrInvalid) {
		t.Errorf("a one day invite on day seven: %v", err)
	}
	c.t = opened.Add(RedeemWindow)
	for _, x := range []string{secret, unopenedSecret} {
		if _, err := s.Redeem(ctx, x, auth.Device{}, ""); !errors.Is(err, ErrInvalid) {
			t.Errorf("at the end of the window: %v", err)
		}
	}
	for id, want := range map[int64]string{first.ID: "active", late.ID: "active", unopened.ID: "expired"} {
		if d, err := s.Get(ctx, id); err != nil || d.State != want || d.InviteOpenUntil != nil {
			t.Errorf("device %d after the window: %+v %v, want %s and closed", id, d, err, want)
		}
	}
	// It joined, so its own browser may still open the link.
	if d, ok, err := s.Rejoin(ctx, secret, late.ID); !ok || err != nil || d.ID != late.ID {
		t.Errorf("rejoin after the window: %v %v", ok, err)
	}
	c.t = time.UnixMilli(minted.Scope.ExpiresAt)
	if _, ok, _ := s.Rejoin(ctx, secret, late.ID); ok {
		t.Error("rejoined after its access expired")
	}
	if d, _ := s.Get(ctx, late.ID); d.State != "expired" {
		t.Errorf("the late device at the invite's expiry: %s", d.State)
	}
}

// Revoking any device closes the link, so whoever was cut off cannot open it
// again, and leaves the invite's other devices as they were.
func TestRevokingOneDeviceClosesTheLinkOnly(t *testing.T) {
	for _, which := range []string{"first", "second"} {
		t.Run(which, func(t *testing.T) {
			s, c := newStore(t)
			ctx := context.Background()
			_, secret, err := s.Mint(ctx, "owner", "Mark", c.scope(30*day))
			if err != nil {
				t.Fatal(err)
			}
			gone, err := s.Redeem(ctx, secret, auth.Device{Name: "Phone"}, "")
			if err != nil {
				t.Fatal(err)
			}
			kept, err := s.Redeem(ctx, secret, auth.Device{Name: "Laptop"}, "")
			if err != nil {
				t.Fatal(err)
			}
			if which == "second" {
				gone, kept = kept, gone
			}
			if _, err := s.Revoke(ctx, gone.ID, "owner"); err != nil {
				t.Fatal(err)
			}
			if _, err := s.Redeem(ctx, secret, auth.Device{}, ""); !errors.Is(err, ErrInvalid) {
				t.Errorf("the link after a revoke, with a device left: %v", err)
			}
			if _, ok, _ := s.Rejoin(ctx, secret, gone.ID); ok {
				t.Error("the revoked device came back with its link")
			}
			if d, _ := s.Get(ctx, gone.ID); d.State != "revoked" {
				t.Errorf("the revoked device: %s", d.State)
			}
			if d, _ := s.Get(ctx, kept.ID); d.State != "active" || d.DevicesUsed != 2 || d.InviteOpenUntil != nil {
				t.Errorf("the other device: %+v, want active, 2 used, closed", d)
			}
		})
	}
	// An invite nobody opened: cancelled, it lets nobody in.
	s, c := newStore(t)
	ctx := context.Background()
	d, secret, err := s.Mint(ctx, "owner", "Mark", c.scope(30*day))
	if err != nil {
		t.Fatal(err)
	}
	if _, err := s.Revoke(ctx, d.ID, "owner"); err != nil {
		t.Fatal(err)
	}
	if _, err := s.Redeem(ctx, secret, auth.Device{}, ""); !errors.Is(err, ErrInvalid) {
		t.Errorf("a cancelled invite: %v", err)
	}
	var seen sql.NullInt64
	_ = s.DB.QueryRow(`SELECT redeemed_at FROM device_tokens WHERE id = ?`, d.ID).Scan(&seen)
	if seen.Valid {
		t.Error("a refused redeem marked the invite redeemed")
	}
}

// Every device of an invite may do exactly what the first may, whatever the
// scope: converting stays off, and no limit stays no limit.
func TestLaterDevicesGetTheSameScope(t *testing.T) {
	s, c := newStore(t)
	ctx := context.Background()
	for _, sc := range []Scope{
		{LibraryIDs: []int64{3}, AllowTranscode: false, MaxResolution: "720p"},
		{LibraryIDs: []int64{1, 2, 3}, AllowTranscode: true},
		{LibraryIDs: []int64{2}, AllowTranscode: false},
	} {
		sc.ExpiresAt = c.t.Add(30 * day).UnixMilli()
		_, secret, err := s.Mint(ctx, "owner", "Mark", sc)
		if err != nil {
			t.Fatal(err)
		}
		var first policy.Policy
		for i, ip := range []string{"192.168.1.1", "192.168.1.2", "192.168.1.3"} {
			d, err := s.Redeem(ctx, secret, auth.Device{Name: "Phone"}, ip)
			if err != nil {
				t.Fatal(err)
			}
			if !reflect.DeepEqual(d.Scope, sc) {
				t.Errorf("device %d has scope %+v, want %+v", i+1, d.Scope, sc)
			}
			if d.LastIP == nil || *d.LastIP != ip {
				t.Errorf("device %d joined from %v, want %s", i+1, d.LastIP, ip)
			}
			// What the server enforces, not only what the list shows.
			p, err := policy.Load(ctx, s.DB, d.UserID, false)
			if err != nil {
				t.Fatal(err)
			}
			p.UserID, p.AsOf = 0, 0
			if i == 0 {
				first = p
			} else if !reflect.DeepEqual(p, first) {
				t.Errorf("device %d is held to %+v, the first to %+v", i+1, p, first)
			}
		}
	}
}

// An invite cancelled before migration 0033 has only revoked_at to say so: no
// window, nothing used.
func TestInviteCancelledBeforeTheUpgradeStaysShut(t *testing.T) {
	s, c := newStore(t)
	ctx := context.Background()
	d, secret, err := s.Mint(ctx, "owner", "Mark", c.scope(30*day))
	if err != nil {
		t.Fatal(err)
	}
	if _, err := s.DB.Exec(`UPDATE device_tokens SET max_devices = 1, redeem_until = NULL, revoked_at = ? WHERE id = ?`, c.t.UnixMilli(), d.ID); err != nil {
		t.Fatal(err)
	}
	if _, err := s.Redeem(ctx, secret, auth.Device{}, ""); !errors.Is(err, ErrInvalid) {
		t.Errorf("a cancelled invite from before the upgrade: %v", err)
	}
	// Control: the same row, not cancelled, still works once.
	if _, err := s.DB.Exec(`UPDATE device_tokens SET revoked_at = NULL WHERE id = ?`, d.ID); err != nil {
		t.Fatal(err)
	}
	if _, err := s.Redeem(ctx, secret, auth.Device{}, ""); err != nil {
		t.Errorf("a live invite from before the upgrade: %v", err)
	}
	if _, err := s.Redeem(ctx, secret, auth.Device{}, ""); !errors.Is(err, ErrInvalid) {
		t.Errorf("its second use: %v", err)
	}
}

// A paired TV is one device of one, with no link to be open.
func TestPairedTVCountsAsOneDevice(t *testing.T) {
	s, c := newStore(t)
	d, err := s.Approve(context.Background(), "owner", "Den TV", c.scope(30*day), auth.Device{Name: "TV"})
	if err != nil || d.DevicesUsed != 1 || d.DevicesAllowed != 1 || d.InviteOpenUntil != nil {
		t.Errorf("a paired TV: %+v %v, want 1 of 1 and no open link", d, err)
	}
}
