package db

import (
	"context"
	"path/filepath"
	"testing"
)

// Migration 0033: every invite made before it keeps the single-use rule. A
// live one works once more, for one device; a spent or revoked one stays shut.
func TestInvitesBeforeTheUpgradeStaySingleUse(t *testing.T) {
	ctx := context.Background()
	conn, err := Open(filepath.Join(t.TempDir(), "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	if _, err := migrateTo(ctx, conn, "", quiet(), 31); err != nil {
		t.Fatal(err)
	}
	for _, q := range []string{
		`INSERT INTO users (id, username, password_hash, device_token, created_at, updated_at) VALUES
			(10, 'device-a', '-', 1, 0, 0), (11, 'device-b', '-', 1, 0, 0), (12, 'device-c', '-', 1, 0, 0), (13, 'device-d', '-', 1, 0, 0), (14, 'device-e', '-', 1, 0, 0)`,
		`INSERT INTO device_tokens (id, user_id, name, source, invite_hash, expires_at, redeemed_at, revoked_at, created_at) VALUES
			(1, 10, 'live', 'invite', x'01', 9000, NULL, NULL, 0),
			(2, 11, 'spent', 'invite', x'02', 9000, 5, NULL, 0),
			(3, 12, 'cancelled', 'invite', x'03', 9000, NULL, 6, 0),
			(4, 13, 'spent and revoked', 'invite', x'04', 9000, 5, 6, 0),
			(5, 14, 'paired', 'pairing', NULL, 9000, 5, NULL, 0)`,
	} {
		if _, err := conn.Exec(q); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
	}
	if _, err := Migrate(ctx, conn, "", quiet()); err != nil {
		t.Fatal(err)
	}
	for id, wantUsed := range map[int]int{1: 0, 2: 1, 3: 0, 4: 1, 5: 1} {
		var used, allowed int
		var expires int64
		var until, invite any
		if err := conn.QueryRow(`SELECT devices_used, max_devices, expires_at, redeem_until, invite_id FROM device_tokens WHERE id = ?`, id).
			Scan(&used, &allowed, &expires, &until, &invite); err != nil {
			t.Fatal(err)
		}
		if used != wantUsed || allowed != 1 || expires != 9000 || until != nil || invite != nil {
			t.Errorf("token %d after the upgrade: %d of %d, expires %d, until %v, invite %v", id, used, allowed, expires, until, invite)
		}
	}
}
