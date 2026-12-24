package audiobook

import (
	"context"
	"io"
	"log/slog"
	"path/filepath"
	"slices"
	"testing"

	"github.com/pete-builds/vcrx-media-server/server/internal/db"
	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

// Apps read a list a page at a time, so books that tie in a sort need one
// fixed order, or a book can be on two pages and another on none.
func TestBooksThatTieSortByID(t *testing.T) {
	ctx := context.Background()
	conn, err := db.Open(filepath.Join(t.TempDir(), "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	if _, err := db.Migrate(ctx, conn, "", slog.New(slog.NewTextHandler(io.Discard, nil))); err != nil {
		t.Fatal(err)
	}
	exec := func(q string, args ...any) {
		t.Helper()
		if _, err := conn.Exec(q, args...); err != nil {
			t.Fatal(err)
		}
	}
	exec(`INSERT INTO libraries (id, name, kind, root_path, created_at, updated_at) VALUES (1, 'Books', 'audiobook', '/books', 0, 0)`)
	// SQLite gives a tie that nothing settles in the order it read the rows.
	// Left with the one index whose keys run against the ids, that is backwards.
	exec(`DROP INDEX audiobook_books_added`)
	exec(`DROP INDEX audiobook_books_author`)
	for id := 1; id <= 6; id++ {
		exec(`INSERT INTO audiobook_books (id, library_id, group_key, folder, title, sort_title, author, author_sort, added_at, updated_at)
			VALUES (?, 1, ?, '', 'Same', 'same', 'One', 'one', 0, 0)`, id, 7-id)
	}

	c := &Catalog{DB: conn}
	for _, sort := range []string{"title", "author", "series", "added", "recent"} {
		var got []int64
		for offset := 0; offset < 6; offset += 2 {
			page, err := c.Books(ctx, policy.Policy{IsAdmin: true}, 1, 1, BookQuery{Sort: sort, Limit: 2, Offset: offset, NoFacets: true})
			if err != nil {
				t.Fatal(err)
			}
			for _, b := range page.Books {
				got = append(got, b.ID)
			}
		}
		want := []int64{1, 2, 3, 4, 5, 6}
		if sort == "added" { // newest first
			slices.Reverse(want)
		}
		if !slices.Equal(got, want) {
			t.Errorf("sort %s: %v, want %v", sort, got, want)
		}
	}
}
