package catalog

import (
	"context"
	"errors"
	"fmt"
	"testing"
)

// A list holds a title its owner may no longer see: nothing says it is there,
// and the titles past a hundred are all on Home.
func TestListsHideAndHoldAll(t *testing.T) {
	f := newHomeFx(t)
	ctx := context.Background()
	films := make([]int64, 150)
	for i := range films {
		films[i] = f.movie(fmt.Sprintf("Film %03d", i), mo{})
	}
	hiddenFilm := f.movie("Zebra", mo{labels: []string{"secret"}})
	l, err := f.c.CreateList(ctx, f.admin, f.friendID, "Mine", hiddenFilm)
	if err != nil {
		t.Fatal(err)
	}
	lists, err := f.c.UserLists(ctx, f.friend, f.friendID, hiddenFilm)
	if err != nil || len(lists) != 1 || lists[0].ItemCount != 0 || lists[0].HasItem {
		t.Errorf("a hidden title shows: %+v %v", lists, err)
	}
	for _, id := range films {
		if err := errors.Join(f.c.SetInList(ctx, f.admin, f.friendID, l.ID, id, true), f.c.SetWatchlisted(ctx, f.admin, f.friendID, id, true)); err != nil {
			t.Fatal(err)
		}
	}
	for _, row := range []string{"watchlist", "my_lists"} {
		built, err := f.c.newHomeQuery(ctx, f.friend, f.friendID, HomeRowSize).slot(row)
		if err != nil || len(built) != 1 || len(built[0].ids) != len(films) {
			t.Errorf("%s does not hold all %d: %v", row, len(films), err)
		}
	}
	// More titles than SQLite takes arguments in one query.
	many := make([]int64, 40000)
	for i := range many {
		many[i] = int64(i + 1)
	}
	if rows, err := f.c.newHomeQuery(ctx, f.friend, f.friendID, HomeRowSize).load([]builtRow{{HomeRow: HomeRow{Kind: "list"}, ids: many}}, true); err != nil || len(rows) != 1 || len(rows[0].Items) != len(films) {
		t.Errorf("a Home of %d titles: %v", len(many), err)
	}
	// Full: one more is refused, one that is there already is not.
	f.exec(`WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM n WHERE x < ?)
		INSERT INTO items (library_id, kind, group_key, title, sort_title, added_at, updated_at)
		SELECT ?, 'movie', 'filler ' || x, 'Filler', 'filler', 1, 1 FROM n`, maxSaved, f.movies)
	f.exec(`INSERT INTO watchlist (user_id, item_id, added_at) SELECT ?, id, 1 FROM items WHERE title = 'Filler' LIMIT ?`, f.friendID, maxSaved-len(films))
	if err := f.c.SetWatchlisted(ctx, f.admin, f.friendID, hiddenFilm, true); !errors.Is(err, ErrListsFull) {
		t.Errorf("one too many: %v", err)
	}
	if err := f.c.SetWatchlisted(ctx, f.admin, f.friendID, films[0], true); err != nil {
		t.Errorf("one already there: %v", err)
	}
}
