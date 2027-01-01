package catalog

import (
	"context"
	"database/sql"
	"errors"
	"strings"
	"unicode/utf8"

	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

// A person's own titles: their watchlist, their ratings and the lists they
// name. All of it is theirs alone, and a title their policy hides is left out
// of every answer and cannot be added or taken off.

const (
	maxListName = 60
	maxLists    = 50
	// maxSaved is how many titles a list or the watchlist holds. The TV has no
	// See all, so Home carries every one of them.
	maxSaved = 1000
)

var (
	ErrListName   = errors.New("a list's name must be 1 to 60 characters")
	ErrListExists = errors.New("you already have a list with that name")
	ErrListsFull  = errors.New("that is as many as fit")
	ErrRating     = errors.New("rating must be 1 to 10")
)

// UserList is one of the caller's lists. ItemCount is the titles in it they
// may see; HasItem is whether the title they asked about is in it.
type UserList struct {
	ID        int64  `json:"id"`
	Name      string `json:"name"`
	ItemCount int    `json:"item_count"`
	HasItem   bool   `json:"has_item"`
}

// UserListDetail is a list with its titles, in the order they were added.
type UserListDetail struct {
	ID    int64         `json:"id"`
	Name  string        `json:"name"`
	Items []ItemSummary `json:"items"`
}

// The kinds a watchlist or list holds, and those a person can rate.
const (
	listedKinds = `('movie', 'show')`
	ratedKinds  = `('movie', 'show', 'season', 'episode')`
)

// visibleTitle is ErrNotFound unless the item is of one of these kinds and the caller may see it.
func (c *Catalog) visibleTitle(ctx context.Context, pol policy.Policy, itemID int64, kinds string) error {
	cond, args := pol.ItemCond("i")
	ids, err := c.queryIDs(ctx, `SELECT i.id FROM items i WHERE i.id = ? AND i.kind IN `+kinds+` AND `+cond, append([]any{itemID}, args...)...)
	if err == nil && len(ids) == 0 {
		return ErrNotFound
	}
	return err
}

// SetWatchlisted puts a movie or show on the caller's watchlist, or takes it off.
func (c *Catalog) SetWatchlisted(ctx context.Context, pol policy.Policy, userID, itemID int64, on bool) error {
	if err := c.visibleTitle(ctx, pol, itemID, listedKinds); err != nil {
		return err
	}
	if !on {
		_, err := c.DB.ExecContext(ctx, `DELETE FROM watchlist WHERE user_id = ? AND item_id = ?`, userID, itemID)
		return err
	}
	// The count is part of the insert, so two adds at once cannot pass the limit.
	res, err := c.DB.ExecContext(ctx, `INSERT INTO watchlist (user_id, item_id, added_at)
		SELECT ?, ?, ? WHERE (SELECT COUNT(*) FROM watchlist WHERE user_id = ?) < ? ON CONFLICT DO NOTHING`,
		userID, itemID, c.now().UnixMilli(), userID, maxSaved)
	return c.added(ctx, res, err, `SELECT item_id FROM watchlist WHERE user_id = ? AND item_id = ?`, userID, itemID)
}

// added is what an insert that stops at a limit came to: nil when the title
// went in or, by the query there, was in already.
func (c *Catalog) added(ctx context.Context, res sql.Result, err error, there string, args ...any) error {
	if err != nil {
		return err
	}
	if n, err := res.RowsAffected(); err != nil || n > 0 {
		return err
	}
	already, err := c.queryIDs(ctx, there, args...)
	if err == nil && len(already) == 0 {
		return ErrListsFull
	}
	return err
}

// SetRating saves the caller's own rating of a movie, show, season or episode, out of ten; 0 clears it.
func (c *Catalog) SetRating(ctx context.Context, pol policy.Policy, userID, itemID int64, rating int) error {
	if rating < 0 || rating > 10 {
		return ErrRating
	}
	if err := c.visibleTitle(ctx, pol, itemID, ratedKinds); err != nil {
		return err
	}
	if rating == 0 {
		_, err := c.DB.ExecContext(ctx, `DELETE FROM user_ratings WHERE user_id = ? AND item_id = ?`, userID, itemID)
		return err
	}
	_, err := c.DB.ExecContext(ctx, `INSERT INTO user_ratings (user_id, item_id, rating, rated_at) VALUES (?, ?, ?, ?)
		ON CONFLICT (user_id, item_id) DO UPDATE SET rating = excluded.rating, rated_at = excluded.rated_at`,
		userID, itemID, rating, c.now().UnixMilli())
	return err
}

// savedRow is how many titles the caller's own rows hold. They chose each
// one, so Home shows them all rather than the first few.
func (q *homeQuery) savedRow(query string, args ...any) ([]int64, error) {
	all := *q
	all.limit = maxSaved
	return all.rankedOnce(query, args...)
}

// watchlist is the caller's watchlist, newest first.
func (q *homeQuery) watchlist() ([]int64, error) {
	return q.savedRow(`SELECT item_id FROM watchlist WHERE user_id = ? ORDER BY added_at DESC, item_id DESC`, q.user)
}

// UserLists are the caller's lists by name. itemID, when not 0, is the title HasItem answers for.
func (c *Catalog) UserLists(ctx context.Context, pol policy.Policy, userID, itemID int64) ([]UserList, error) {
	cond, args := pol.ItemCond("i")
	rows, err := c.DB.QueryContext(ctx, `SELECT l.id, l.name,
			(SELECT COUNT(*) FROM user_list_items li JOIN items i ON i.id = li.item_id WHERE li.list_id = l.id AND `+cond+`),
			EXISTS (SELECT 1 FROM user_list_items li JOIN items i ON i.id = li.item_id WHERE li.list_id = l.id AND li.item_id = ? AND `+cond+`)
		FROM user_lists l WHERE l.user_id = ? ORDER BY l.name`, append(append(append(append([]any{}, args...), itemID), args...), userID)...)
	if err != nil {
		return nil, err
	}
	out := []UserList{}
	err = each(rows, func() error {
		var l UserList
		if err := rows.Scan(&l.ID, &l.Name, &l.ItemCount, &l.HasItem); err != nil {
			return err
		}
		out = append(out, l)
		return nil
	})
	return out, err
}

// listName is the name of one of the caller's lists; ErrNotFound for anyone else's.
func (c *Catalog) listName(ctx context.Context, userID, listID int64) (string, error) {
	var name string
	err := c.DB.QueryRowContext(ctx, `SELECT name FROM user_lists WHERE id = ? AND user_id = ?`, listID, userID).Scan(&name)
	if errors.Is(err, sql.ErrNoRows) {
		return "", ErrNotFound
	}
	return name, err
}

// listTitles are a list's titles in the order they were added. It asks for the
// owner itself, as every query of a list does: the list may go between two.
const listTitles = `SELECT li.item_id FROM user_list_items li JOIN user_lists l ON l.id = li.list_id
	WHERE li.list_id = ? AND l.user_id = ? ORDER BY li.added_at, li.item_id`

// userList is one list's name and its titles, in the order they were added.
func (q *homeQuery) userList(listID int64) (string, []int64, error) {
	name, err := q.c.listName(q.ctx, q.user, listID)
	if err != nil {
		return "", nil, err
	}
	ids, err := q.savedRow(listTitles, listID, q.user)
	return name, ids, err
}

// UserList is one of the caller's lists with every title in it they may see.
func (c *Catalog) UserList(ctx context.Context, pol policy.Policy, userID, listID int64) (UserListDetail, error) {
	name, err := c.listName(ctx, userID, listID)
	if err != nil {
		return UserListDetail{}, err
	}
	ids, err := c.queryIDs(ctx, listTitles, listID, userID)
	if err != nil {
		return UserListDetail{}, err
	}
	items, err := c.Summaries(ctx, pol, userID, ids)
	if items == nil {
		items = []ItemSummary{}
	}
	return UserListDetail{ID: listID, Name: name, Items: items}, err
}

// CreateList makes a list, holding itemID when that is not 0.
func (c *Catalog) CreateList(ctx context.Context, pol policy.Policy, userID int64, name string, itemID int64) (UserList, error) {
	name = strings.Join(strings.Fields(name), " ")
	if name == "" || utf8.RuneCountInString(name) > maxListName {
		return UserList{}, ErrListName
	}
	if itemID != 0 {
		if err := c.visibleTitle(ctx, pol, itemID, listedKinds); err != nil {
			return UserList{}, err
		}
	}
	tx, err := c.DB.BeginTx(ctx, nil)
	if err != nil {
		return UserList{}, err
	}
	defer func() { _ = tx.Rollback() }()
	var count int
	var exists bool
	if err := tx.QueryRowContext(ctx, `SELECT COUNT(*), COALESCE(MAX(name = ?), 0) FROM user_lists WHERE user_id = ?`, name, userID).Scan(&count, &exists); err != nil {
		return UserList{}, err
	}
	if exists {
		return UserList{}, ErrListExists
	}
	if count >= maxLists {
		return UserList{}, ErrListsFull
	}
	now := c.now().UnixMilli()
	res, err := tx.ExecContext(ctx, `INSERT INTO user_lists (user_id, name, created_at) VALUES (?, ?, ?)`, userID, name, now)
	if err != nil {
		return UserList{}, err
	}
	out := UserList{Name: name}
	if out.ID, err = res.LastInsertId(); err != nil {
		return UserList{}, err
	}
	if itemID != 0 {
		if _, err := tx.ExecContext(ctx, `INSERT INTO user_list_items (list_id, item_id, added_at) VALUES (?, ?, ?)`, out.ID, itemID, now); err != nil {
			return UserList{}, err
		}
		out.ItemCount, out.HasItem = 1, true
	}
	return out, tx.Commit()
}

// DeleteList deletes one of the caller's lists. Its titles stay in the library.
func (c *Catalog) DeleteList(ctx context.Context, userID, listID int64) error {
	res, err := c.DB.ExecContext(ctx, `DELETE FROM user_lists WHERE id = ? AND user_id = ?`, listID, userID)
	if err != nil {
		return err
	}
	if n, err := res.RowsAffected(); err != nil || n == 0 {
		return errors.Join(err, ErrNotFound)
	}
	return nil
}

// SetInList adds a movie or show to one of the caller's lists, or takes it out.
func (c *Catalog) SetInList(ctx context.Context, pol policy.Policy, userID, listID, itemID int64, in bool) error {
	if _, err := c.listName(ctx, userID, listID); err != nil {
		return err
	}
	if err := c.visibleTitle(ctx, pol, itemID, listedKinds); err != nil {
		return err
	}
	if !in {
		_, err := c.DB.ExecContext(ctx, `DELETE FROM user_list_items WHERE item_id = ? AND list_id IN (SELECT id FROM user_lists WHERE id = ? AND user_id = ?)`,
			itemID, listID, userID)
		return err
	}
	res, err := c.DB.ExecContext(ctx, `INSERT INTO user_list_items (list_id, item_id, added_at)
		SELECT l.id, ?, ? FROM user_lists l WHERE l.id = ? AND l.user_id = ?
			AND (SELECT COUNT(*) FROM user_list_items WHERE list_id = l.id) < ? ON CONFLICT DO NOTHING`,
		itemID, c.now().UnixMilli(), listID, userID, maxSaved)
	err = c.added(ctx, res, err, `SELECT item_id FROM user_list_items WHERE list_id = ? AND item_id = ?`, listID, itemID)
	if errors.Is(err, ErrListsFull) {
		// Nothing goes into a list deleted meanwhile either.
		if _, gone := c.listName(ctx, userID, listID); gone != nil {
			return gone
		}
	}
	return err
}
