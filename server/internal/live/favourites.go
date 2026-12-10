package live

import (
	"context"
	"database/sql"
	"errors"
)

// Favourites and recently watched channels are each person's own: every
// account, household profile and invited device is a users row, as for watch
// state. Both key on the channel's id, which a playlist's refresh keeps (Sync
// matches a channel by its tvg-id or stream URL). A channel turned off, gone
// from its playlist, or out of the caller's grant drops out of both lists
// when they are read, without an error; a removed provider's channels take
// their rows with them.

// RecentLimit is how many recently watched channels are kept for each person.
const RecentLimit = 20

// visible is ErrNotFound unless a viewer with the grant (allowed) may watch the channel.
func (s *Store) visible(ctx context.Context, id int64, allowed bool) error {
	if !allowed {
		return ErrNotFound
	}
	var one int
	err := s.DB.QueryRowContext(ctx, `SELECT 1 FROM channels WHERE id = ? AND enabled = 1 AND gone = 0`, id).Scan(&one)
	if errors.Is(err, sql.ErrNoRows) {
		return ErrNotFound
	}
	return err
}

// SetFavourite adds a channel to a person's favourites (on) or takes it off.
// Either is done once however often it is asked. ErrNotFound for a channel
// the person may not watch.
func (s *Store) SetFavourite(ctx context.Context, userID, channelID int64, on, allowed bool) error {
	if err := s.visible(ctx, channelID, allowed); err != nil {
		return err
	}
	var err error
	if on {
		_, err = s.DB.ExecContext(ctx, `INSERT INTO live_favourites (user_id, channel_id, added_at) VALUES (?, ?, ?)
			ON CONFLICT (user_id, channel_id) DO NOTHING`, userID, channelID, s.now())
	} else {
		_, err = s.DB.ExecContext(ctx, `DELETE FROM live_favourites WHERE user_id = ? AND channel_id = ?`, userID, channelID)
	}
	return err
}

// Favourites lists a person's favourite channels that they may watch now, in
// the guide's order. Empty without the grant.
func (s *Store) Favourites(ctx context.Context, userID int64, allowed bool) ([]Channel, error) {
	if !allowed {
		return []Channel{}, nil
	}
	return s.list(ctx, false, `JOIN live_favourites f ON f.channel_id = c.id AND f.user_id = ?
		WHERE c.enabled = 1 AND c.gone = 0 `+channelOrder, userID)
}

// RecordWatched notes that a person started watching a channel, and keeps
// only their RecentLimit newest. The watch path calls it once the stream is
// running, so a client can neither forge nor forget it.
func (s *Store) RecordWatched(ctx context.Context, userID, channelID int64) error {
	tx, err := s.DB.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	if _, err := tx.ExecContext(ctx, `INSERT INTO live_recent (user_id, channel_id, watched_at) VALUES (?, ?, ?)
		ON CONFLICT (user_id, channel_id) DO UPDATE SET watched_at = excluded.watched_at`, userID, channelID, s.now()); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM live_recent WHERE user_id = ? AND channel_id NOT IN (
			SELECT channel_id FROM live_recent WHERE user_id = ? ORDER BY watched_at DESC, channel_id DESC LIMIT ?)`,
		userID, userID, RecentLimit); err != nil {
		return err
	}
	return tx.Commit()
}

// Recent lists the channels a person watched last that they may still watch,
// newest first. Empty without the grant.
func (s *Store) Recent(ctx context.Context, userID int64, allowed bool) ([]Channel, error) {
	if !allowed {
		return []Channel{}, nil
	}
	return s.list(ctx, false, `JOIN live_recent r ON r.channel_id = c.id AND r.user_id = ?
		WHERE c.enabled = 1 AND c.gone = 0 ORDER BY r.watched_at DESC, c.id DESC`, userID)
}
