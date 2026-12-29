package auth

import (
	"context"
	"database/sql"

	"github.com/pete-builds/vcrx-media-server/server/internal/db"
)

// EndPlaybacks ends the open playback sessions matching where with a message for
// the viewer, and returns their ids, so the caller cuts what is still being
// sent.
func EndPlaybacks(ctx context.Context, tx *sql.Tx, where string, args []any, now int64, msg, by string) ([]string, error) {
	ids, err := openSessions(ctx, tx, where, args)
	if err != nil {
		return nil, err
	}
	for _, id := range ids {
		if _, err := tx.ExecContext(ctx, `UPDATE playback_sessions SET state = 'stopped', ended_at = ?, last_event_at = ?,
			terminated_message = ?, terminated_by = NULLIF(?, '') WHERE id = ? AND ended_at IS NULL`, now, now, msg, by, id); err != nil {
			return nil, err
		}
	}
	return ids, nil
}

func openSessions(ctx context.Context, tx *sql.Tx, where string, args []any) ([]string, error) {
	rows, err := tx.QueryContext(ctx, `SELECT id FROM playback_sessions WHERE ended_at IS NULL AND `+where, args...)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	var ids []string
	for rows.Next() {
		var id string
		if err := rows.Scan(&id); err != nil {
			return nil, err
		}
		ids = append(ids, id)
	}
	return ids, rows.Err()
}

// endSignIns ends the sign-ins matching where (on auth_sessions), and what
// plays under them. It returns those playbacks. One whose sign-in only ran out
// is under none any more, and plays to its end.
func endSignIns(ctx context.Context, tx *sql.Tx, where string, arg any, msg, by string) ([]string, error) {
	open, err := EndPlaybacks(ctx, tx, `auth_session_id IN (SELECT id FROM auth_sessions WHERE `+where+`)`, []any{arg}, db.NowMs(), msg, by)
	if err != nil {
		return nil, err
	}
	_, err = tx.ExecContext(ctx, `DELETE FROM auth_sessions WHERE `+where, arg)
	return open, err
}
