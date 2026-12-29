// Package remote lets a phone or a browser control a TV that has agreed to it,
// and moves playback between TVs. The database holds only the pairings
// (Store); everything live, which TVs are connected, what they report and the
// commands on their way to them, is in memory (Hub), so a restart loses
// nothing that matters. See docs/REMOTE-CONTROL.md for the protocol.
//
// This package knows sign-ins, not people: who may control whom, and which
// titles a controller may be told about, is decided by the api package.
package remote

import (
	"context"
	"database/sql"
	"errors"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
)

var (
	// ErrNotPaired covers a pairing that never existed, has ended, or belongs
	// to someone else: they get one answer.
	ErrNotPaired = errors.New("not paired")
	// ErrTooManyPairings is a TV or a controller at MaxPairings.
	ErrTooManyPairings = errors.New("too many pairings")
)

// MaxPairings is how many controllers one TV, and TVs one controller, may have.
const MaxPairings = 20

// Pairing is one controller sign-in's permission to control one TV sign-in.
// Both sides are live sign-ins of enabled accounts when Store returns it.
type Pairing struct {
	ID         int64
	CreatedAt  int64
	TV         End
	Controller End
}

// End is one side of a pairing.
type End struct {
	Session  auth.SessionKey
	UserID   int64
	IsAdmin  bool
	UserName string
	Device   string
	Client   string
}

type Store struct {
	DB  *sql.DB
	Now func() time.Time
}

func (s *Store) now() int64 {
	if s.Now != nil {
		return s.Now().UnixMilli()
	}
	return time.Now().UnixMilli()
}

const pairingCols = `SELECT p.id, p.created_at,
		ts.token_hash, tu.id, tu.is_admin, COALESCE(NULLIF(tu.display_name, ''), tu.username), COALESCE(ts.device_name, ''), COALESCE(ts.client, ''),
		cs.token_hash, cu.id, cu.is_admin, COALESCE(NULLIF(cu.display_name, ''), cu.username), COALESCE(cs.device_name, ''), COALESCE(cs.client, '')` + livePairings

// livePairings are those whose two sign-ins still count. A row outlives an
// expired sign-in until the hourly clean-up.
const livePairings = `
	FROM remote_pairings p
	JOIN auth_sessions ts ON ts.id = p.tv_session_id JOIN users tu ON tu.id = ts.user_id
	JOIN auth_sessions cs ON cs.id = p.controller_session_id JOIN users cu ON cu.id = cs.user_id
	WHERE ts.expires_at > ? AND cs.expires_at > ? AND tu.disabled = 0 AND cu.disabled = 0`

func (s *Store) list(ctx context.Context, where string, args ...any) ([]Pairing, error) {
	now := s.now()
	rows, err := s.DB.QueryContext(ctx, pairingCols+where+` ORDER BY p.id`, append([]any{now, now}, args...)...)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	var out []Pairing
	for rows.Next() {
		var p Pairing
		var tv, controller []byte
		if err := rows.Scan(&p.ID, &p.CreatedAt,
			&tv, &p.TV.UserID, &p.TV.IsAdmin, &p.TV.UserName, &p.TV.Device, &p.TV.Client,
			&controller, &p.Controller.UserID, &p.Controller.IsAdmin, &p.Controller.UserName, &p.Controller.Device, &p.Controller.Client); err != nil {
			return nil, err
		}
		copy(p.TV.Session[:], tv)
		copy(p.Controller.Session[:], controller)
		out = append(out, p)
	}
	return out, rows.Err()
}

// All lists every pairing, for an admin.
func (s *Store) All(ctx context.Context) ([]Pairing, error) { return s.list(ctx, "") }

// ForController lists the TVs a sign-in may control.
func (s *Store) ForController(ctx context.Context, session auth.SessionKey) ([]Pairing, error) {
	return s.list(ctx, ` AND cs.token_hash = ?`, session[:])
}

// ForTV lists the controllers a TV has let in.
func (s *Store) ForTV(ctx context.Context, session auth.SessionKey) ([]Pairing, error) {
	return s.list(ctx, ` AND ts.token_hash = ?`, session[:])
}

// Get finds one pairing.
func (s *Store) Get(ctx context.Context, id int64) (Pairing, error) {
	ps, err := s.list(ctx, ` AND p.id = ?`, id)
	if err != nil {
		return Pairing{}, err
	}
	if len(ps) == 0 {
		return Pairing{}, ErrNotPaired
	}
	return ps[0], nil
}

// Pair records that controller may control tv. tv comes from a pairing code
// kept in memory, so the insert checks that the sign-in the code was made for
// is still there and still the same person's. Pairing again keeps the pairing.
func (s *Store) Pair(ctx context.Context, tv TVIdentity, controller auth.Session) (Pairing, error) {
	tx, err := s.DB.BeginTx(ctx, nil)
	if err != nil {
		return Pairing{}, err
	}
	defer func() { _ = tx.Rollback() }()
	var id, tvSession int64
	err = tx.QueryRowContext(ctx, `INSERT INTO remote_pairings (tv_session_id, controller_session_id, created_at)
		SELECT ts.id, cs.id, ? FROM auth_sessions ts, auth_sessions cs
		WHERE ts.token_hash = ? AND ts.user_id = ? AND ts.expires_at > ? AND cs.token_hash = ?
		ON CONFLICT (tv_session_id, controller_session_id) DO UPDATE SET created_at = excluded.created_at
		RETURNING id, tv_session_id`, s.now(), tv.Session[:], tv.UserID, s.now(), controller.Key[:]).Scan(&id, &tvSession)
	if errors.Is(err, sql.ErrNoRows) {
		return Pairing{}, ErrNotPaired
	}
	if err != nil {
		return Pairing{}, err
	}
	var phones, tvs int
	if err := tx.QueryRowContext(ctx, `SELECT COALESCE(SUM(p.tv_session_id = ?), 0), COALESCE(SUM(p.controller_session_id = ?), 0)`+livePairings+` AND (p.tv_session_id = ? OR p.controller_session_id = ?)`,
		tvSession, controller.ID, s.now(), s.now(), tvSession, controller.ID).Scan(&phones, &tvs); err != nil {
		return Pairing{}, err
	}
	if phones > MaxPairings || tvs > MaxPairings {
		return Pairing{}, ErrTooManyPairings
	}
	if err := tx.Commit(); err != nil {
		return Pairing{}, err
	}
	return s.Get(ctx, id)
}

// Remove ends a pairing.
func (s *Store) Remove(ctx context.Context, id int64) error {
	_, err := s.DB.ExecContext(ctx, `DELETE FROM remote_pairings WHERE id = ?`, id)
	return err
}

// Move hands a pairing on to the sign-in that replaced the TV's at a profile
// switch. Pairings not moved end with the old sign-in. The new one is found by
// its key, as in Pair: it may have ended by now, and its row id be another's.
func (s *Store) Move(ctx context.Context, id int64, to TVIdentity) error {
	res, err := s.DB.ExecContext(ctx, `UPDATE remote_pairings SET tv_session_id = ts.id FROM auth_sessions ts
		WHERE remote_pairings.id = ? AND ts.token_hash = ? AND ts.user_id = ? AND ts.expires_at > ?`,
		id, to.Session[:], to.UserID, s.now())
	if err != nil {
		return err
	}
	if n, err := res.RowsAffected(); err != nil || n == 0 {
		return errors.Join(err, ErrNotPaired)
	}
	return nil
}
