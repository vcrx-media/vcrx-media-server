package db

import (
	"context"
	"path/filepath"
	"testing"
)

// Migration 0029: kids' profiles lose the audio grants every library by
// default gave them; everyone else's grants, and kids' video grants, stay.
func TestKidsLoseDefaultAudioGrants(t *testing.T) {
	ctx := context.Background()
	conn, err := Open(filepath.Join(t.TempDir(), "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	if _, err := migrateTo(ctx, conn, "", quiet(), 28); err != nil {
		t.Fatal(err)
	}
	for _, q := range []string{
		`INSERT INTO libraries (id, name, kind, root_path, created_at, updated_at) VALUES
			(1, 'Movies', 'movie', '/m', 0, 0), (2, 'Music', 'music', '/a', 0, 0), (3, 'Books', 'audiobook', '/b', 0, 0), (4, 'TV', 'show', '/t', 0, 0)`,
		`INSERT INTO users (id, username, password_hash, kid, household, created_at, updated_at) VALUES
			(10, 'kid', '-', 1, 1, 0, 0), (11, 'grown', '-', 0, 1, 0, 0)`,
		`INSERT INTO library_grants (user_id, library_id) SELECT u.id, l.id FROM users u, libraries l`,
	} {
		if _, err := conn.Exec(q); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
	}
	if _, err := migrateTo(ctx, conn, "", quiet(), 29); err != nil {
		t.Fatal(err)
	}
	grants := func(user int64) []int64 {
		rows, err := conn.Query(`SELECT library_id FROM library_grants WHERE user_id = ? ORDER BY library_id`, user)
		if err != nil {
			t.Fatal(err)
		}
		defer func() { _ = rows.Close() }()
		var out []int64
		for rows.Next() {
			var id int64
			if err := rows.Scan(&id); err != nil {
				t.Fatal(err)
			}
			out = append(out, id)
		}
		if err := rows.Err(); err != nil {
			t.Fatal(err)
		}
		return out
	}
	if g := grants(10); len(g) != 2 || g[0] != 1 || g[1] != 4 {
		t.Errorf("the kid's grants after 0029: %v, want movies and TV (1, 4)", g)
	}
	if g := grants(11); len(g) != 4 {
		t.Errorf("an adult's grants after 0029: %v, want all four", g)
	}
}
