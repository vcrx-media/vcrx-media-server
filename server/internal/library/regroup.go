package library

// Merging and splitting movie versions.
//
// The scanner files every movie under a key. A file's natural key comes from
// its names (movieKey); an item owns its group_key plus every key merged into
// it, listed in items.extra under "merged_keys"; and a key of the form
// "p:<path relative to the root>" pins one file. Each scan routes a file to the
// item owning its pin key, else the item owning its natural key, else a new
// item. Merge and split only move keys and versions between items, so a rescan
// reproduces what an admin did instead of undoing it, and a file that arrives
// later under a merged key joins the merged movie.
//
// Shows with one TMDb id merge the same way (foldShow): the show's merged_keys
// route its files. There is no pin or split for a show.

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"slices"
	"sort"
	"strings"
	"time"
)

const (
	// pinPrefix starts the group_key of an item made by splitting one file
	// off. The automatic TMDb merge never touches such an item.
	pinPrefix = "p:"
	// mergedKeysField is the items.extra entry listing keys merged into an item.
	mergedKeysField = "merged_keys"
)

var (
	// ErrItemNotFound means no movie, or no version, has that id.
	ErrItemNotFound = errors.New("no such item")
	// ErrNotMovie means a merge or split named something other than a movie.
	ErrNotMovie = errors.New("only movies can be merged or split")
	// ErrOtherLibrary means a merge named movies from different libraries.
	ErrOtherLibrary = errors.New("movies from different libraries cannot be merged")
	// ErrNothingToMerge means a merge named no movie besides the target.
	ErrNothingToMerge = errors.New("name at least one other movie to merge")
	// ErrOnlyVersion means a split named a movie's only file.
	ErrOnlyVersion = errors.New("this is the movie's only version, so there is nothing to split it from")
	// ErrAccessDiffers means a merge named movies whose content ratings or
	// labels differ. Access rules judge a movie by its rating and labels, so
	// merging them would let one copy's files out under the other's.
	ErrAccessDiffers = errors.New("these movies have different content ratings or labels")
)

func pinKey(rel string) string { return pinPrefix + rel }

// mergedKeys reads the keys merged into an item from its extra column.
func mergedKeys(extra map[string]any) []string {
	raw, _ := extra[mergedKeysField].([]any)
	out := make([]string, 0, len(raw))
	for _, v := range raw {
		if s, ok := v.(string); ok && s != "" {
			out = append(out, s)
		}
	}
	return out
}

// routed is the item a movie file belongs to by an admin's split or a merge,
// or nil when the file follows its natural key.
func (st *state) routed(p *plan) *itemRow {
	pin := pinKey(p.v.rel)
	if it := st.byKey[identity("movie", 0, pin)]; it != nil {
		return it
	}
	if it := st.alias[pin]; it != nil {
		return it
	}
	return st.alias[p.movieKey]
}

// libraryBusy reports a scan running in the library. Merge and split refuse
// then: the scan holds its own picture of the items and would write against
// rows that no longer exist.
func libraryBusy(ctx context.Context, tx *sql.Tx, libraryID, nowMs int64) error {
	var n int
	if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM scan_runs WHERE library_id = ? AND status = 'running' AND started_at > ?`,
		libraryID, nowMs-staleRunAfter.Milliseconds()).Scan(&n); err != nil {
		return err
	}
	if n > 0 {
		return ErrScanRunning
	}
	return nil
}

type movieRow struct {
	id, library int64
	kind, key   string
	title       string
	extra       map[string]any
	locked      bool
}

func loadMovie(ctx context.Context, tx *sql.Tx, id int64) (movieRow, error) {
	m, err := loadItem(ctx, tx, id)
	if err == nil && m.kind != "movie" {
		return m, ErrNotMovie
	}
	return m, err
}

func loadItem(ctx context.Context, tx *sql.Tx, id int64) (movieRow, error) {
	m := movieRow{id: id}
	var extra, locked string
	err := tx.QueryRowContext(ctx, `SELECT library_id, kind, group_key, title, extra, locked_fields FROM items WHERE id = ?`, id).
		Scan(&m.library, &m.kind, &m.key, &m.title, &extra, &locked)
	if errors.Is(err, sql.ErrNoRows) {
		return m, fmt.Errorf("%w: %d", ErrItemNotFound, id)
	}
	if err != nil {
		return m, err
	}
	if json.Unmarshal([]byte(extra), &m.extra) != nil || m.extra == nil {
		m.extra = map[string]any{}
	}
	m.locked = len(parseLocked(locked)) > 0
	return m, nil
}

// access is what access rules judge a movie by: its content rating, and the
// labels set by hand or by an NFO. Labels a collection stamps are left out;
// they are worked out again from the merged movie on the next build.
type access struct {
	title, rating string
	labels        []string
}

func accessOf(ctx context.Context, tx *sql.Tx, id int64) (access, error) {
	var a access
	if err := tx.QueryRowContext(ctx, `SELECT title, UPPER(TRIM(IFNULL(content_rating, ''))) FROM items WHERE id = ?`, id).
		Scan(&a.title, &a.rating); err != nil {
		return a, err
	}
	rows, err := tx.QueryContext(ctx, `SELECT LOWER(l.name) FROM item_labels il JOIN labels l ON l.id = il.label_id
		WHERE il.item_id = ? AND il.source IN ('manual', 'nfo') ORDER BY 1`, id)
	if err != nil {
		return a, err
	}
	defer func() { _ = rows.Close() }()
	for rows.Next() {
		var n string
		if err := rows.Scan(&n); err != nil {
			return a, err
		}
		a.labels = append(a.labels, n)
	}
	return a, rows.Err()
}

// differs says how two movies' access differs, or "" when it does not.
func (a access) differs(b access) string {
	show := func(s string) string {
		if s == "" {
			return "none"
		}
		return s
	}
	switch {
	case a.rating != b.rating:
		return fmt.Sprintf("content rating %s against %s", show(a.rating), show(b.rating))
	case !slices.Equal(a.labels, b.labels):
		return fmt.Sprintf("labels [%s] against [%s]", strings.Join(a.labels, ", "), strings.Join(b.labels, ", "))
	}
	return ""
}

func saveKeys(ctx context.Context, tx *sql.Tx, m movieRow, keys []string, nowMs int64) error {
	sort.Strings(keys)
	keys = slices.Compact(keys)
	if len(keys) == 0 {
		delete(m.extra, mergedKeysField)
	} else {
		m.extra[mergedKeysField] = keys
	}
	b, err := json.Marshal(m.extra)
	if err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx, `UPDATE items SET extra = ?, updated_at = ? WHERE id = ?`, string(b), nowMs, m.id)
	return err
}

// settleMissing marks an item missing exactly when it has no file on disk.
func settleMissing(ctx context.Context, tx *sql.Tx, id, nowMs int64) error {
	_, err := tx.ExecContext(ctx, `UPDATE items SET missing_since = CASE
		WHEN EXISTS (SELECT 1 FROM media_versions v WHERE v.item_id = items.id AND v.missing_since IS NULL) THEN NULL
		ELSE COALESCE(missing_since, ?) END WHERE id = ?`, nowMs, id)
	return err
}

// Merge folds the movies in from into the movie into: their files become its
// versions, and everything people did with them comes along (see fold). It is
// one transaction, so a failure leaves the library exactly as it was, and it
// refuses while the library is being scanned.
func Merge(ctx context.Context, db *sql.DB, into int64, from []int64) error {
	return inTx(ctx, db, func(tx *sql.Tx) error {
		nowMs := time.Now().UnixMilli()
		target, err := loadMovie(ctx, tx, into)
		if err != nil {
			return err
		}
		if err := libraryBusy(ctx, tx, target.library, nowMs); err != nil {
			return err
		}
		var others []movieRow
		seen := map[int64]bool{into: true}
		for _, id := range from {
			if seen[id] {
				continue
			}
			seen[id] = true
			m, err := loadMovie(ctx, tx, id)
			if err != nil {
				return err
			}
			if m.library != target.library {
				return ErrOtherLibrary
			}
			others = append(others, m)
		}
		if len(others) == 0 {
			return ErrNothingToMerge
		}
		want, err := accessOf(ctx, tx, target.id)
		if err != nil {
			return err
		}
		for _, m := range others {
			got, err := accessOf(ctx, tx, m.id)
			if err != nil {
				return err
			}
			if why := want.differs(got); why != "" {
				return fmt.Errorf("%w: %q has %s; give them the same rating and labels first, or keep them apart", ErrAccessDiffers, got.title, why)
			}
		}
		return fold(ctx, tx, target, others, nowMs)
	})
}

// fold moves every version and every piece of user data from others onto
// target, takes over their keys, and deletes them. The target keeps its own
// title, metadata and match. Watch state is combined per user: played if
// either was, play counts added, the position from whichever changed last.
// Playback history moves over. Labels are united, so a label that hides a
// title from someone still hides the merged one; ratings, tags and artwork
// fill only what the target lacks; collection membership is united. Callers
// have checked the movies share a content rating and labels. Those labels are
// then held as set by hand: only the target's NFO is read from now on, and a
// rewrite of it must not drop a label the other copy's file still declares.
func fold(ctx context.Context, tx *sql.Tx, target movieRow, others []movieRow, nowMs int64) error {
	keys := mergedKeys(target.extra)
	for _, m := range others {
		keys = append(keys, m.key)
		keys = append(keys, mergedKeys(m.extra)...)
		if err := moveOnto(ctx, tx, target.id, m.id, nowMs); err != nil {
			return err
		}
	}
	if err := saveKeys(ctx, tx, target, keys, nowMs); err != nil {
		return err
	}
	return settleMissing(ctx, tx, target.id, nowMs)
}

// moveOnto moves the files, user data and metadata of one item onto another of
// the same kind, as fold describes, and deletes it. Child items are not moved.
func moveOnto(ctx context.Context, tx *sql.Tx, into, from, nowMs int64) error {
	steps := []string{
		`UPDATE media_versions SET item_id = :into, updated_at = :now WHERE item_id = :from`,
		`INSERT INTO watch_state (user_id, item_id, position_ms, duration_ms, played, play_count, last_version_id, last_played_at, updated_at)
			SELECT user_id, :into, position_ms, duration_ms, played, play_count, last_version_id, last_played_at, updated_at
			FROM watch_state WHERE item_id = :from
			ON CONFLICT (user_id, item_id) DO UPDATE SET
				played = MAX(watch_state.played, excluded.played),
				play_count = watch_state.play_count + excluded.play_count,
				position_ms = CASE WHEN excluded.updated_at > watch_state.updated_at THEN excluded.position_ms ELSE watch_state.position_ms END,
				duration_ms = CASE WHEN excluded.updated_at > watch_state.updated_at THEN excluded.duration_ms ELSE watch_state.duration_ms END,
				last_version_id = CASE WHEN excluded.updated_at > watch_state.updated_at THEN excluded.last_version_id ELSE watch_state.last_version_id END,
				last_played_at = NULLIF(MAX(IFNULL(watch_state.last_played_at, 0), IFNULL(excluded.last_played_at, 0)), 0),
				updated_at = MAX(watch_state.updated_at, excluded.updated_at)`,
		`UPDATE playback_sessions SET item_id = :into WHERE item_id = :from`,
		`UPDATE item_labels SET source = 'manual' WHERE item_id = :into AND source = 'nfo'
			AND label_id IN (SELECT label_id FROM item_labels WHERE item_id = :from AND source IN ('manual', 'nfo'))`,
		`INSERT OR IGNORE INTO item_labels (item_id, label_id, source)
			SELECT :into, label_id, CASE source WHEN 'collection' THEN 'collection' ELSE 'manual' END FROM item_labels WHERE item_id = :from`,
		`INSERT OR IGNORE INTO item_ratings (item_id, source, value, votes) SELECT :into, source, value, votes FROM item_ratings WHERE item_id = :from`,
		`INSERT OR IGNORE INTO item_tags (item_id, kind, value, position, role, person_id) SELECT :into, b.kind, b.value, b.position, b.role, b.person_id
			FROM item_tags b WHERE b.item_id = :from AND NOT EXISTS (SELECT 1 FROM item_tags a WHERE a.item_id = :into AND a.kind = b.kind)`,
		`INSERT OR IGNORE INTO artwork (item_id, kind, source, source_path, url, cache_path, width, height, updated_at)
			SELECT :into, kind, source, source_path, url, cache_path, width, height, updated_at FROM artwork WHERE item_id = :from`,
		`INSERT OR IGNORE INTO collection_items (collection_id, item_id, position) SELECT collection_id, :into, position FROM collection_items WHERE item_id = :from`,
		`UPDATE item_extras SET item_id = :into, updated_at = :now WHERE item_id = :from`,
		`INSERT INTO item_markers (item_id, kind, start_ms, end_ms, confidence, source, cleared, updated_at)
			SELECT :into, kind, start_ms, end_ms, confidence, source, cleared, updated_at FROM item_markers WHERE item_id = :from
			ON CONFLICT (item_id, kind) DO UPDATE SET start_ms = excluded.start_ms, end_ms = excluded.end_ms, confidence = excluded.confidence,
				source = excluded.source, cleared = excluded.cleared, updated_at = excluded.updated_at
				WHERE excluded.source = 'manual' AND item_markers.source <> 'manual'`,
		`INSERT OR IGNORE INTO up_next_dismissed (user_id, show_id, dismissed_at) SELECT user_id, :into, dismissed_at FROM up_next_dismissed WHERE show_id = :from`,
		`INSERT OR IGNORE INTO picks_dismissed (user_id, item_id, dismissed_at) SELECT user_id, :into, dismissed_at FROM picks_dismissed WHERE item_id = :from`,
		`INSERT OR IGNORE INTO watchlist (user_id, item_id, added_at) SELECT user_id, :into, added_at FROM watchlist WHERE item_id = :from`,
		`INSERT OR IGNORE INTO user_ratings (user_id, item_id, rating, rated_at) SELECT user_id, :into, rating, rated_at FROM user_ratings WHERE item_id = :from`,
		`INSERT OR IGNORE INTO user_list_items (list_id, item_id, added_at) SELECT list_id, :into, added_at FROM user_list_items WHERE item_id = :from`,
		`UPDATE items SET added_at = MIN(added_at, (SELECT added_at FROM items WHERE id = :from)) WHERE id = :into`,
		`DELETE FROM items WHERE id = :from`,
	}
	for _, q := range steps {
		if _, err := tx.ExecContext(ctx, q, sql.Named("into", into), sql.Named("from", from), sql.Named("now", nowMs)); err != nil {
			return fmt.Errorf("merge %d into %d: %w", from, into, err)
		}
	}
	return nil
}

// childPairs lists the children of show or season from that into already has
// under the same key, as (into's child, from's child).
func childPairs(ctx context.Context, tx *sql.Tx, into, from int64) ([][2]int64, error) {
	rows, err := tx.QueryContext(ctx, `SELECT a.id, b.id FROM items b JOIN items a ON a.parent_id = ? AND a.kind = b.kind AND a.group_key = b.group_key
		WHERE b.parent_id = ? ORDER BY b.id`, into, from)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	var out [][2]int64
	for rows.Next() {
		var p [2]int64
		if err := rows.Scan(&p[0], &p[1]); err != nil {
			return nil, err
		}
		out = append(out, p)
	}
	return out, rows.Err()
}

// treeDiffers says how the access of two shows, or of a season or episode both
// have, differs, or "" when none does.
func treeDiffers(ctx context.Context, tx *sql.Tx, into, from int64) (string, error) {
	a, err := accessOf(ctx, tx, into)
	if err != nil {
		return "", err
	}
	b, err := accessOf(ctx, tx, from)
	if err != nil {
		return "", err
	}
	if why := a.differs(b); why != "" {
		return why, nil
	}
	pairs, err := childPairs(ctx, tx, into, from)
	if err != nil {
		return "", err
	}
	for _, p := range pairs {
		if why, err := treeDiffers(ctx, tx, p[0], p[1]); why != "" || err != nil {
			return why, err
		}
	}
	return "", nil
}

// foldTree folds a show, season or episode into another: children only from has
// move over whole, children both have are folded in turn.
func foldTree(ctx context.Context, tx *sql.Tx, into, from, nowMs int64) error {
	pairs, err := childPairs(ctx, tx, into, from)
	if err != nil {
		return err
	}
	for _, p := range pairs {
		if err := foldTree(ctx, tx, p[0], p[1], nowMs); err != nil {
			return err
		}
	}
	if _, err := tx.ExecContext(ctx, `UPDATE items SET parent_id = ?, updated_at = ? WHERE parent_id = ?`, into, nowMs, from); err != nil {
		return err
	}
	if err := moveOnto(ctx, tx, into, from, nowMs); err != nil {
		return err
	}
	// Present when a file or a child is; the scan's own rule.
	_, err = tx.ExecContext(ctx, `UPDATE items SET missing_since = CASE
		WHEN EXISTS (SELECT 1 FROM media_versions v WHERE v.item_id = items.id AND v.missing_since IS NULL)
			OR EXISTS (SELECT 1 FROM items c WHERE c.parent_id = items.id AND c.missing_since IS NULL) THEN NULL
		ELSE COALESCE(missing_since, ?) END WHERE id = ?`, nowMs, into)
	return err
}

// foldShow folds the shows in others into target and takes over their keys.
func foldShow(ctx context.Context, tx *sql.Tx, target movieRow, others []movieRow, nowMs int64) error {
	keys := mergedKeys(target.extra)
	for _, m := range others {
		keys = append(append(keys, m.key), mergedKeys(m.extra)...)
		if err := foldTree(ctx, tx, target.id, m.id, nowMs); err != nil {
			return err
		}
	}
	return saveKeys(ctx, tx, target, keys, nowMs)
}

// Split moves one version out of its movie into a movie of its own and
// returns the new item's id. The new item is keyed on the file's path, which
// is the record that keeps it apart: scans route the file to it, and the
// automatic TMDb merge leaves it alone. It starts as a copy of the movie it
// came from (metadata, match, labels, collections), so it is no easier to see
// than before; Fix Match can then point it at the right title. History of that
// file, and resume points on it, go with it. One transaction; refuses while
// the library is being scanned.
func Split(ctx context.Context, db *sql.DB, versionID int64) (int64, error) {
	var newID int64
	err := inTx(ctx, db, func(tx *sql.Tx) error {
		nowMs := time.Now().UnixMilli()
		var itemID int64
		var rel string
		err := tx.QueryRowContext(ctx, `SELECT item_id, rel_path FROM media_versions WHERE id = ?`, versionID).Scan(&itemID, &rel)
		if errors.Is(err, sql.ErrNoRows) {
			return fmt.Errorf("%w: version %d", ErrItemNotFound, versionID)
		}
		if err != nil {
			return err
		}
		src, err := loadMovie(ctx, tx, itemID)
		if err != nil {
			return err
		}
		if err := libraryBusy(ctx, tx, src.library, nowMs); err != nil {
			return err
		}
		var n int
		if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM media_versions WHERE item_id = ?`, itemID).Scan(&n); err != nil {
			return err
		}
		if n < 2 {
			return ErrOnlyVersion
		}
		// The copy keeps everything but the merged keys, which stay with the
		// movie the other files are still filed under.
		extra := map[string]any{}
		for k, v := range src.extra {
			if k != mergedKeysField {
				extra[k] = v
			}
		}
		b, err := json.Marshal(extra)
		if err != nil {
			return err
		}
		res, err := tx.ExecContext(ctx, `INSERT INTO items (library_id, kind, parent_id, group_key, title, sort_title, original_title, year,
				overview, tagline, content_rating, runtime_ms, premiere_date, tmdb_id, imdb_id, tmdb_collection_id, metadata_source,
				locked_fields, extra, missing_since, added_at, updated_at)
			SELECT i.library_id, 'movie', NULL, ?, i.title, i.sort_title, i.original_title, i.year, i.overview, i.tagline, i.content_rating,
				i.runtime_ms, i.premiere_date, i.tmdb_id, i.imdb_id, i.tmdb_collection_id, i.metadata_source, i.locked_fields, ?,
				v.missing_since, v.added_at, ?
			FROM items i JOIN media_versions v ON v.id = ? WHERE i.id = ?`, pinKey(rel), string(b), nowMs, versionID, itemID)
		if err != nil {
			return fmt.Errorf("split version %d: %w", versionID, err)
		}
		if newID, err = res.LastInsertId(); err != nil {
			return err
		}
		steps := []string{
			`INSERT INTO item_tags (item_id, kind, value, position, role, person_id) SELECT :to, kind, value, position, role, person_id FROM item_tags WHERE item_id = :from`,
			`INSERT INTO item_ratings (item_id, source, value, votes) SELECT :to, source, value, votes FROM item_ratings WHERE item_id = :from`,
			`INSERT INTO item_labels (item_id, label_id, source) SELECT :to, label_id, source FROM item_labels WHERE item_id = :from`,
			`INSERT INTO artwork (item_id, kind, source, source_path, url, cache_path, width, height, updated_at)
				SELECT :to, kind, source, source_path, url, cache_path, width, height, updated_at FROM artwork WHERE item_id = :from`,
			`INSERT INTO collection_items (collection_id, item_id, position) SELECT collection_id, :to, position FROM collection_items WHERE item_id = :from`,
			// Enrichment replaces only values it wrote itself, so the copy takes
			// its record too; otherwise Fix Match on the new item would keep the
			// old title's plot.
			`INSERT INTO tmdb_state (item_id, status, tmdb_id, match_key, written, reason, checked_at)
				SELECT :to, status, tmdb_id, match_key, written, reason, checked_at FROM tmdb_state WHERE item_id = :from`,
			`INSERT INTO watch_state (user_id, item_id, position_ms, duration_ms, played, play_count, last_version_id, last_played_at, updated_at)
				SELECT user_id, :to, position_ms, duration_ms, played, play_count, last_version_id, last_played_at, updated_at
				FROM watch_state WHERE item_id = :from AND last_version_id = :version`,
			`UPDATE watch_state SET last_version_id = NULL WHERE item_id = :from AND last_version_id = :version`,
			`UPDATE playback_sessions SET item_id = :to WHERE item_id = :from AND version_id = :version`,
			`UPDATE media_versions SET item_id = :to, updated_at = :now WHERE id = :version`,
		}
		for _, q := range steps {
			if _, err := tx.ExecContext(ctx, q, sql.Named("to", newID), sql.Named("from", itemID), sql.Named("version", versionID),
				sql.Named("now", nowMs)); err != nil {
				return fmt.Errorf("split version %d: %w", versionID, err)
			}
		}
		// If the file came in through a merge of an earlier split, its pin
		// now belongs to the new item alone.
		keys := slices.DeleteFunc(mergedKeys(src.extra), func(k string) bool { return k == pinKey(rel) })
		if err := saveKeys(ctx, tx, src, keys, nowMs); err != nil {
			return err
		}
		return settleMissing(ctx, tx, itemID, nowMs)
	})
	if err != nil {
		return 0, err
	}
	return newID, nil
}

// MergeByTMDb merges movies in one library that TMDb (or an NFO) gave the same
// id: a 4K and a 1080p copy in separate folders become one movie with two
// versions, and a show split by its release names becomes one show. Items an
// admin split off are never merged. libraryID 0 means every library; a library being
// scanned is skipped, since its scan runs this itself when it finishes. Copies
// whose content ratings or labels differ stay apart, and the report says why.
func MergeByTMDb(ctx context.Context, db *sql.DB, libraryID int64) (MergeReport, error) {
	return mergeByTMDb(ctx, db, libraryID, time.Now().UnixMilli(), false)
}

// autoMergeable picks the items the automatic merge may touch: movies with a
// TMDb id, never one an admin split off, and shows whose match has a recorded
// reason other than popularity. Popularity is a guess between namesakes, and two
// different shows put together would play one's episodes as copies of the other's.
const autoMergeable = `tmdb_id > 0 AND (kind = 'movie' AND group_key NOT LIKE '` + pinPrefix + `%'
	OR kind = 'show' AND EXISTS (SELECT 1 FROM tmdb_state s WHERE s.item_id = items.id AND s.status = 'matched'
		AND s.reason <> '' AND s.reason NOT LIKE '%popularity%'))`

// MergeReport is what an automatic merge did: how many movies and shows it merged away,
// and why it left any copies apart.
type MergeReport struct {
	Merged int
	Apart  []string
}

// Log reports a merge: what it merged, and each pair it kept apart.
func (r MergeReport) Log(log *slog.Logger) {
	if r.Merged > 0 {
		log.Info("merged copies with the same TMDb id", "merged", r.Merged)
	}
	for _, why := range r.Apart {
		log.Info("copies with the same TMDb id left apart", "why", why)
	}
}

func mergeByTMDb(ctx context.Context, db *sql.DB, libraryID, nowMs int64, inScan bool) (MergeReport, error) {
	var rep MergeReport
	q := `SELECT library_id, tmdb_id, kind FROM items WHERE ` + autoMergeable
	args := []any{}
	if libraryID != 0 {
		q += ` AND library_id = ?`
		args = append(args, libraryID)
	}
	groups, err := tmdbGroups(ctx, db, q+` GROUP BY library_id, tmdb_id, kind HAVING COUNT(*) > 1 ORDER BY library_id, tmdb_id, kind`, args...)
	if err != nil {
		return rep, err
	}
	for _, g := range groups {
		var apart []string
		merged := 0
		err := inTx(ctx, db, func(tx *sql.Tx) error {
			if !inScan {
				if err := libraryBusy(ctx, tx, g.library, nowMs); err != nil {
					return err
				}
			}
			// Read again inside the transaction: the set may have changed.
			ids, err := txIDs(ctx, tx, `SELECT id FROM items WHERE library_id = ? AND tmdb_id = ? AND kind = ? AND `+autoMergeable+` ORDER BY id`,
				g.library, g.tmdb, g.kind)
			if err != nil || len(ids) < 2 {
				return err
			}
			var ms []movieRow
			for _, id := range ids {
				m, err := loadItem(ctx, tx, id)
				if err != nil {
					return err
				}
				ms = append(ms, m)
			}
			// The survivor is the movie an admin edited by hand, else the oldest
			// (lowest id): its links, its place in Continue Watching and its
			// metadata stay as they were.
			best := 0
			for i, m := range ms {
				if m.locked && !ms[best].locked {
					best = i
				}
			}
			target := ms[best]
			// A copy rated or labelled differently stays a movie of its own:
			// merged, its files would be judged by the survivor's rating.
			var others []movieRow
			for i, m := range ms {
				if i == best {
					continue
				}
				// Against every show joining too, not only the survivor: two of
				// them may share an episode the survivor lacks.
				with, why := target.id, ""
				for _, o := range append([]movieRow{target}, others...) {
					if why, err = treeDiffers(ctx, tx, o.id, m.id); err != nil {
						return err
					}
					if why != "" {
						with = o.id
						break
					}
				}
				if why != "" {
					apart = append(apart, fmt.Sprintf("%q (item %d) kept apart from item %d, TMDb %d: %s", m.title, m.id, with, g.tmdb, why))
					continue
				}
				others = append(others, m)
			}
			if len(others) == 0 {
				return nil
			}
			merge := fold
			if g.kind == "show" {
				merge = foldShow
			}
			if err := merge(ctx, tx, target, others, nowMs); err != nil {
				return err
			}
			merged = len(others)
			return nil
		})
		if errors.Is(err, ErrScanRunning) {
			continue
		}
		if err != nil {
			return rep, fmt.Errorf("merge TMDb %d in library %d: %w", g.tmdb, g.library, err)
		}
		rep.Merged += merged
		rep.Apart = append(rep.Apart, apart...)
	}
	return rep, nil
}

type tmdbGroup struct {
	library, tmdb int64
	kind          string
}

func tmdbGroups(ctx context.Context, db *sql.DB, q string, args ...any) ([]tmdbGroup, error) {
	rows, err := db.QueryContext(ctx, q, args...)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	var out []tmdbGroup
	for rows.Next() {
		var g tmdbGroup
		if err := rows.Scan(&g.library, &g.tmdb, &g.kind); err != nil {
			return nil, err
		}
		out = append(out, g)
	}
	return out, rows.Err()
}

func txIDs(ctx context.Context, tx *sql.Tx, q string, args ...any) ([]int64, error) {
	rows, err := tx.QueryContext(ctx, q, args...)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	var ids []int64
	for rows.Next() {
		var id int64
		if err := rows.Scan(&id); err != nil {
			return nil, err
		}
		ids = append(ids, id)
	}
	return ids, rows.Err()
}

// inTx runs fn in one write transaction and commits only if it succeeds.
func inTx(ctx context.Context, db *sql.DB, fn func(*sql.Tx) error) error {
	tx, err := db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	if err := fn(tx); err != nil {
		return err
	}
	return tx.Commit()
}
