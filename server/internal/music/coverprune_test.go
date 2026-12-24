package music

import (
	"context"
	"io"
	"log/slog"
	"os"
	"path/filepath"
	"testing"

	"github.com/pete-builds/vcrx-media-server/server/internal/db"
)

func TestPruneKeepsTheCoversStillNamed(t *testing.T) {
	ctx := context.Background()
	dir := t.TempDir()
	conn, err := db.Open(filepath.Join(dir, "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	if _, err := db.Migrate(ctx, conn, "", slog.New(slog.NewTextHandler(io.Discard, nil))); err != nil {
		t.Fatal(err)
	}
	for _, q := range []string{
		`INSERT INTO libraries (id, name, kind, root_path, created_at, updated_at) VALUES (1, 'Music', 'music', '/share/music', 0, 0)`,
		`INSERT INTO libraries (id, name, kind, root_path, created_at, updated_at) VALUES (2, 'Books', 'audiobook', '/share/books', 0, 0)`,
		`INSERT INTO music_artists (id, library_id, group_key, name, sort_name, image_path, added_at, updated_at) VALUES (1, 1, 'a', 'A', 'A', 'A/artist.jpg', 0, 0)`,
		`INSERT INTO music_albums (library_id, artist_id, group_key, folder, title, sort_title, cover_source, cover_path, added_at, updated_at)
			VALUES (1, 1, 'b', 'A/B', 'B', 'B', 'file', 'A/B/cover.jpg', 0, 0)`,
		`INSERT INTO audiobook_books (library_id, group_key, folder, title, sort_title, author, author_sort, cover_source, cover_path, added_at, updated_at)
			VALUES (2, 'c', 'D/C', 'C', 'C', 'D', 'D', 'file', 'D/C/cover.jpg', 0, 0)`,
	} {
		if _, err := conn.Exec(q); err != nil {
			t.Fatal(err)
		}
	}
	c := &Covers{Catalog: &Catalog{DB: conn}, CacheDir: filepath.Join(dir, "cache")}
	write := func(name ...string) string {
		p := filepath.Join(append([]string{c.CacheDir}, name...)...)
		if err := os.MkdirAll(filepath.Dir(p), 0o750); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, []byte("x"), 0o600); err != nil {
			t.Fatal(err)
		}
		return p
	}
	keep := []string{
		write(coverVariant("/share/music", "A/artist.jpg", 96), "cover-v.jpg"),
		write(coverVariant("/share/music", "A/B/cover.jpg", 320), "cover-v.jpg"),
		write(coverVariant("/share/books", "D/C/cover.jpg", 1000), "cover-v.jpg"),
		write("cover-being-written.jpg"),
	}
	drop := []string{
		write(coverVariant("/share/music", "A/Deleted/cover.jpg", 320), "cover-v.jpg"),
		write("0123456789abcdef0123456789abcdef.jpg"),
	}
	if err := c.Prune(ctx); err != nil {
		t.Fatal(err)
	}
	for _, p := range keep {
		if _, err := os.Stat(p); err != nil {
			t.Errorf("deleted %s", p)
		}
	}
	for _, p := range drop {
		if _, err := os.Stat(p); err == nil {
			t.Errorf("kept %s", p)
		}
	}
}
