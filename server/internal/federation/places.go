package federation

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"

	"github.com/pete-builds/vcrx-media-server/server/internal/playback"
)

// PlaceOf names whose place it is, and in what. TitleHash is Detail.Hash.
type PlaceOf struct {
	UserID, PeerID, ItemID int64
	TitleHash              string
}

// Hash tells a title from another one that has its id later, by what the
// friend's server says it is, without keeping what that was.
func (d Detail) Hash() string {
	b, _ := json.Marshal([]any{d.Kind, d.Title, d.Year, d.ShowTitle, d.SeasonNumber, d.EpisodeNumber})
	sum := sha256.Sum256(b)
	return hex.EncodeToString(sum[:])
}

// Over says whether at is so near the end that the title counts as watched.
func Over(at int64, durationMs *int64) bool {
	return durationMs != nil && *durationMs > 0 && float64(at) >= playback.PlayedFraction*float64(*durationMs)
}

// Place is where the person goes on, or 0.
func (s *Store) Place(ctx context.Context, of PlaceOf) (int64, error) {
	var at int64
	err := s.DB.QueryRowContext(ctx, `SELECT position_ms FROM peer_places
		WHERE user_id = ? AND peer_id = ? AND item_id = ? AND title_hash = ?`, of.UserID, of.PeerID, of.ItemID, of.TitleHash).Scan(&at)
	if errors.Is(err, sql.ErrNoRows) {
		err = nil
	}
	return at, err
}

// FinishPlace forgets the place at, for a title that turns out to be over there.
// Another place, saved from elsewhere since, stays.
func (s *Store) FinishPlace(ctx context.Context, of PlaceOf, at int64) error {
	_, err := s.DB.ExecContext(ctx, `DELETE FROM peer_places
		WHERE user_id = ? AND peer_id = ? AND item_id = ? AND title_hash = ? AND position_ms = ?`, of.UserID, of.PeerID, of.ItemID, of.TitleHash, at)
	return err
}

// SavePlace keeps where the person stopped. As for this server's own titles,
// the first seconds and the end are no place: then nothing is kept. Nor is
// anything after the link has ended.
func (s *Store) SavePlace(ctx context.Context, of PlaceOf, at int64, durationMs *int64) error {
	if at < playback.MinResumeMs || Over(at, durationMs) {
		_, err := s.DB.ExecContext(ctx, `DELETE FROM peer_places WHERE user_id = ? AND peer_id = ? AND item_id = ?`, of.UserID, of.PeerID, of.ItemID)
		return err
	}
	_, err := s.DB.ExecContext(ctx, `INSERT INTO peer_places (user_id, peer_id, item_id, title_hash, position_ms)
		SELECT ?, id, ?, ?, ? FROM peers WHERE id = ? AND state <> ?
		ON CONFLICT (user_id, peer_id, item_id) DO UPDATE SET title_hash = excluded.title_hash, position_ms = excluded.position_ms`,
		of.UserID, of.ItemID, of.TitleHash, at, of.PeerID, StateUnlinked)
	return err
}
