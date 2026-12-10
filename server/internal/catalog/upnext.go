package catalog

import (
	"context"
	"sort"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/policy"
)

// UpNextWindow is how long after finishing an episode its show keeps
// offering the next one on Home.
const UpNextWindow = 60 * 24 * time.Hour

type recent struct {
	id int64
	at int64
}

// continueWatching is Home's first row, like Plex's: films and episodes in
// progress, and for each show whose last episode the user finished recently,
// the episode after it. Most recent activity first.
func (c *Catalog) continueWatching(ctx context.Context, pol policy.Policy, userID int64, now time.Time) ([]int64, error) {
	cond, args := pol.ItemCond("i")
	var out []recent
	inProgressShows := map[int64]bool{}
	rows, err := c.DB.QueryContext(ctx, `SELECT i.id, w.last_played_at, COALESCE(sh.id, 0) FROM items i
		JOIN watch_state w ON w.item_id = i.id AND w.user_id = ?
		LEFT JOIN items se ON se.id = i.parent_id AND i.kind = 'episode' LEFT JOIN items sh ON sh.id = se.parent_id
		WHERE i.kind IN ('movie', 'episode') AND w.played = 0 AND w.position_ms > 0 AND `+cond+`
		ORDER BY w.last_played_at DESC LIMIT 20`, append([]any{userID}, args...)...)
	if err != nil {
		return nil, err
	}
	err = each(rows, func() error {
		var r recent
		var show int64
		if err := rows.Scan(&r.id, &r.at, &show); err != nil {
			return err
		}
		if show > 0 {
			inProgressShows[show] = true
		}
		out = append(out, r)
		return nil
	})
	if err != nil {
		return nil, err
	}

	// The last finished episode per show, within the window.
	rows, err = c.DB.QueryContext(ctx, `SELECT i.id, w.last_played_at, sh.id FROM items i
		JOIN watch_state w ON w.item_id = i.id AND w.user_id = ?
		JOIN items se ON se.id = i.parent_id JOIN items sh ON sh.id = se.parent_id
		WHERE i.kind = 'episode' AND w.played = 1 AND w.last_played_at >= ? AND `+cond+`
		ORDER BY w.last_played_at DESC`, append([]any{userID, now.Add(-UpNextWindow).UnixMilli()}, args...)...)
	if err != nil {
		return nil, err
	}
	type finished struct{ ep, at, show int64 }
	var last []finished
	seen := map[int64]bool{}
	err = each(rows, func() error {
		var f finished
		if err := rows.Scan(&f.ep, &f.at, &f.show); err != nil {
			return err
		}
		if !seen[f.show] {
			seen[f.show] = true
			last = append(last, f)
		}
		return nil
	})
	if err != nil {
		return nil, err
	}
	dismissed := map[int64]int64{}
	rows, err = c.DB.QueryContext(ctx, `SELECT show_id, dismissed_at FROM up_next_dismissed WHERE user_id = ?`, userID)
	if err != nil {
		return nil, err
	}
	err = each(rows, func() error {
		var show, at int64
		if err := rows.Scan(&show, &at); err != nil {
			return err
		}
		dismissed[show] = at
		return nil
	})
	if err != nil {
		return nil, err
	}
	for _, f := range last {
		// Removed from the row after this episode was finished: stay away until
		// the next one is.
		if inProgressShows[f.show] || len(out) >= 40 || dismissed[f.show] >= f.at {
			continue
		}
		next, err := c.FollowingEpisode(ctx, pol, userID, f.ep)
		if err != nil {
			return nil, err
		}
		if next == nil || next.Watch.Played || next.Watch.PositionMs > 0 {
			continue
		}
		out = append(out, recent{id: next.ID, at: f.at})
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].at > out[j].at })
	if len(out) > 20 {
		out = out[:20]
	}
	ids := make([]int64, len(out))
	for i, r := range out {
		ids[i] = r.id
	}
	return ids, nil
}

// upNextMovies is Home's Up Next row for films: for each film series (a TMDb
// collection) the caller has finished at least one film of, the first film
// of it they have not finished, in the series' own order (release order, as
// its automatic collection is). One per series, the series finished most
// recently first. A series whose next film is in progress gives nothing
// here, since Continue Watching already holds that film. Every candidate
// passes the caller's policy, so a film they may not open is never offered
// (the series moves on to the next one they may); a finished film counts
// even once it has left the disk, so reclaiming watched films does not end a
// series' row. A film the caller finished in another library (the same TMDb
// id) counts as finished here too.
func (q *homeQuery) upNextMovies() ([]int64, error) {
	rows, err := q.c.DB.QueryContext(q.ctx, `WITH done AS (
			SELECT f.tmdb_collection_id AS coll, f.tmdb_id AS tmdb, COALESCE(w.last_played_at, w.updated_at) AS at
			FROM watch_state w JOIN items f ON f.id = w.item_id
			WHERE w.user_id = ? AND w.played = 1 AND f.kind = 'movie' AND f.tmdb_collection_id IS NOT NULL),
		series AS (SELECT coll, MAX(at) AS last FROM done GROUP BY coll)
		SELECT series.coll, i.id, COALESCE(ws.position_ms, 0) FROM series JOIN items i ON i.tmdb_collection_id = series.coll
		LEFT JOIN watch_state ws ON ws.item_id = i.id AND ws.user_id = ?
		WHERE i.kind = 'movie' AND i.parent_id IS NULL AND COALESCE(ws.played, 0) = 0
			AND (i.tmdb_id IS NULL OR i.tmdb_id NOT IN (SELECT tmdb FROM done WHERE tmdb IS NOT NULL)) AND `+q.cond+`
		ORDER BY series.last DESC, series.coll, COALESCE(i.year, 9999), COALESCE(i.premiere_date, ''), i.sort_title, i.id`,
		append([]any{q.user, q.user}, q.args...)...)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	ids := []int64{}
	seen := map[int64]bool{}
	err = each(rows, func() error {
		var coll, id, pos int64
		if err := rows.Scan(&coll, &id, &pos); err != nil {
			return err
		}
		if seen[coll] {
			return nil
		}
		seen[coll] = true
		if pos == 0 && len(ids) < q.limit {
			ids = append(ids, id)
		}
		return nil
	})
	return ids, err
}
