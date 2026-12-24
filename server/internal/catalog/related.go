package catalog

import (
	"context"
	"database/sql"
	"errors"
	"slices"
	"strconv"
	"strings"

	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

// relatedCandidates is how many ranked titles Related reads to fill its row
// after leaving out second copies of a title.
const relatedCandidates = 3 * HomeRowSize

// Related is the row under a movie's or show's page: titles of the same kind
// the caller may see. The rest of its film series comes first, in release
// order, then titles alike by alikeCTE's score, nearest in year and best
// rated first. The title itself and its other copies are never listed, and a
// title held in two libraries is listed once. A season or an episode has no
// row. A title the caller may not see is ErrNotFound.
func (c *Catalog) Related(ctx context.Context, pol policy.Policy, userID, itemID int64) ([]ItemSummary, error) {
	q := c.newHomeQuery(ctx, pol, userID, relatedCandidates)
	var kind string
	err := c.DB.QueryRowContext(ctx, `SELECT i.kind FROM items i WHERE i.id = ? AND `+q.cond,
		append([]any{itemID}, q.args...)...).Scan(&kind)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, ErrNotFound
	}
	if err != nil {
		return nil, err
	}
	if kind != "movie" && kind != "show" {
		return []ItemSummary{}, nil
	}
	// A copy shares the TMDb or IMDb id, or, where either has no TMDb id, the
	// title and year.
	ids, err := q.rankedOnce(`WITH `+alikeCTE+`,
		an AS (SELECT tmdb_id, imdb_id, title, year FROM items WHERE id = ?)
		SELECT i.id FROM s JOIN items i ON i.id = s.id CROSS JOIN an
		WHERE s.score >= `+strconv.Itoa(minAlikeScore)+` AND i.parent_id IS NULL AND i.kind = ? AND `+q.libCond+`
			AND NOT COALESCE(i.tmdb_id = an.tmdb_id, 0) AND NOT COALESCE(i.imdb_id = an.imdb_id AND i.imdb_id <> '', 0)
			AND NOT ((i.tmdb_id IS NULL OR an.tmdb_id IS NULL) AND i.title = an.title COLLATE NOCASE AND i.year IS an.year)
		ORDER BY s.series DESC,
			CASE WHEN s.series THEN COALESCE(i.year, 9999) END, CASE WHEN s.series THEN COALESCE(i.premiere_date, '') END,
			s.score DESC, ABS(i.year - an.year) IS NULL, ABS(i.year - an.year),
			`+scoreOf+` IS NULL, `+scoreOf+` DESC, i.sort_title COLLATE NOCASE, i.id`,
		itemID, itemID, itemID, itemID, kind, sqlArgs(q.libArgs))
	if err != nil {
		return nil, err
	}
	ids, err = q.oneCopyEach(ids, HomeRowSize)
	if err != nil {
		return nil, err
	}
	return c.Summaries(ctx, pol, userID, ids)
}

// filmID is what tells one title's copies from another title.
type filmID struct {
	tmdb, year  sql.NullInt64
	imdb, title string
}

// sameTitle reports whether two items are copies: they share a TMDb or IMDb
// id, or, where either has no TMDb id, the title and year. Related's query
// leaves out the anchor's copies by the same rule.
func (a filmID) sameTitle(b filmID) bool {
	if a.tmdb.Valid && b.tmdb.Valid && a.tmdb == b.tmdb || a.imdb != "" && a.imdb == b.imdb {
		return true
	}
	return (!a.tmdb.Valid || !b.tmdb.Valid) && a.title == b.title && a.year == b.year
}

// oneCopyEach keeps one of each title among ids, in order, up to n: the first
// copy with a TMDb id, or the first of all when none has one. The ids are
// already filtered by the caller's policy, so a hidden copy never decides
// which one stays.
func (q *homeQuery) oneCopyEach(ids []int64, n int) ([]int64, error) {
	if len(ids) == 0 {
		return ids, nil
	}
	rows, err := q.c.DB.QueryContext(q.ctx, `SELECT id, tmdb_id, COALESCE(imdb_id, ''), title, year FROM items
		WHERE id IN (`+placeholders(len(ids))+`)`, int64Args(ids)...)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	films := make(map[int64]filmID, len(ids))
	err = each(rows, func() error {
		var id int64
		var f filmID
		if err := rows.Scan(&id, &f.tmdb, &f.imdb, &f.title, &f.year); err != nil {
			return err
		}
		f.title = strings.ToLower(f.title)
		films[id] = f
		return nil
	})
	if err != nil {
		return nil, err
	}
	// Matched copies are chosen first, so that one without a TMDb id never
	// stands for, and so removes, two different films of its name.
	kept := map[int64]bool{}
	var chosen []filmID
	for _, matched := range []bool{true, false} {
		for _, id := range ids {
			f := films[id]
			if f.tmdb.Valid == matched && !slices.ContainsFunc(chosen, f.sameTitle) {
				chosen = append(chosen, f)
				kept[id] = true
			}
		}
	}
	out := []int64{}
	for _, id := range ids {
		if kept[id] && len(out) < n {
			out = append(out, id)
		}
	}
	return out, nil
}
