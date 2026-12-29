package subsearch

import (
	"context"
	"database/sql"
	"errors"
	"log/slog"
	"strconv"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/opensubtitles"
	"github.com/pete-builds/vcrx-media-server/server/internal/podcasts"
)

// The automatic fetch looks for each preferred language once per version,
// and only for versions that arrived after it was turned on: switching it on
// for a whole library would spend months of a free account's 20 a day.
// Nothing found is retried after 6 hours, a day, 4 days and 16 days, because
// subtitles for a new episode often appear a day or two after it airs; then
// it gives up for good.

const autoWatermark = "subtitles.auto_fetch_after_version_id"

// refusalWait is how long the automatic fetch pauses after a refused key or
// account, or a quota refusal that does not say when the quota resets.
const refusalWait = 24 * time.Hour

// autoCleaned marks that the tries an older version counted for a refused key
// have been forgotten.
const autoCleaned = "subtitles.auto_fetch_errors_cleared"

// MaxAutoAttempts is how many searches a version gets before giving up.
const MaxAutoAttempts = 4

func backoff(attempts int) time.Duration {
	d := 6 * time.Hour
	for i := 1; i < attempts; i++ {
		d *= 4
	}
	return d
}

// InitAuto records where the automatic fetch starts: versions added from now
// on. It is idempotent; the first call wins.
func (s *Service) InitAuto(ctx context.Context) error {
	var maxID int64
	if err := s.DB.QueryRowContext(ctx, `SELECT COALESCE(MAX(id), 0) FROM media_versions`).Scan(&maxID); err != nil {
		return err
	}
	_, err := s.DB.ExecContext(ctx, `INSERT INTO settings (key, value, updated_at) VALUES (?, ?, ?) ON CONFLICT (key) DO NOTHING`,
		autoWatermark, strconv.FormatInt(maxID, 10), s.now().UnixMilli())
	if err != nil {
		return err
	}
	return s.forgetOldErrors(ctx)
}

// forgetOldErrors gives versions whose last try ended in an error another
// chance, once: a refused key used to count as such a try. Other tries are
// kept: a broken link spent a download, and a "gave_up" row does not say what
// its last try met.
func (s *Service) forgetOldErrors(ctx context.Context) error {
	var done int
	if err := s.DB.QueryRowContext(ctx, `SELECT COUNT(*) FROM settings WHERE key = ?`, autoCleaned).Scan(&done); err != nil || done > 0 {
		return err
	}
	if _, err := s.DB.ExecContext(ctx, `DELETE FROM subtitle_fetch_attempts WHERE last_result = 'error'`); err != nil {
		return err
	}
	_, err := s.DB.ExecContext(ctx, `INSERT INTO settings (key, value, updated_at) VALUES (?, '1', ?) ON CONFLICT (key) DO NOTHING`,
		autoCleaned, s.now().UnixMilli())
	return err
}

// Kick asks the running loop for a pass soon, after a scan added files.
func (s *Service) Kick() {
	select {
	case s.kick <- struct{}{}:
	default:
	}
}

// RunAuto passes over new versions after every Kick and every interval until
// ctx ends. A pass that cannot reach the provider simply waits for the next.
func (s *Service) RunAuto(ctx context.Context, interval time.Duration) {
	t := time.NewTicker(interval)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-s.kick:
		case <-t.C:
		}
		_, _ = s.autoRound(ctx)
	}
}

// autoRound is one pass and what the log says of it. A pause is logged once,
// when it starts.
func (s *Service) autoRound(ctx context.Context) (int, error) {
	n, err := s.AutoPass(ctx)
	if err != nil && !s.now().Before(s.pauseUntil) {
		s.Log.Info("automatic subtitle fetch paused", "fetched", n, "why", err.Error())
	} else if n > 0 {
		s.Log.Info("automatic subtitle fetch", "fetched", n)
	}
	return n, err
}

type candidate struct {
	version int64
	lang    string
}

// AutoPass fetches the preferred languages for new versions that have no
// full (not forced-only) subtitle in them. It stops at the first sign that
// the provider cannot help right now (offline, rate limited, quota used up,
// key or account refused)
// and leaves those versions for the next pass without counting an attempt.
func (s *Service) AutoPass(ctx context.Context) (int, error) {
	if !s.CanDownload() {
		return 0, ErrOff
	}
	if s.now().Before(s.pauseUntil) {
		return 0, s.pauseWhy
	}
	if q := s.Provider.LastQuota(); q.Known && q.Remaining <= 0 && q.ResetAt.After(s.now()) {
		err := &opensubtitles.QuotaError{Quota: q}
		s.pause(err)
		return 0, err
	}
	var after int64
	var v string
	err := s.DB.QueryRowContext(ctx, `SELECT value FROM settings WHERE key = ?`, autoWatermark).Scan(&v)
	if errors.Is(err, sql.ErrNoRows) {
		return 0, errors.New("automatic fetch not initialised")
	}
	if err != nil {
		return 0, err
	}
	after, _ = strconv.ParseInt(v, 10, 64)

	var todo []candidate
	for _, lang := range s.Languages {
		ids, err := s.missing(ctx, after, lang)
		if err != nil {
			return 0, err
		}
		for _, id := range ids {
			todo = append(todo, candidate{id, lang})
		}
	}

	fetched, refused := 0, 0
	for _, c := range todo {
		if ctx.Err() != nil {
			return fetched, ctx.Err()
		}
		result, err := s.autoOne(ctx, c)
		var link *opensubtitles.LinkError
		if errors.As(err, &link) {
			// The download was counted but the file never came. Remember the
			// try, or every pass would spend another download on it.
			s.Log.Warn("automatic subtitle fetch: download link failed", "version", c.version, "language", c.lang, "err", err)
			if rerr := s.recordAttempt(ctx, c, "link_failed"); rerr != nil {
				return fetched, rerr
			}
			// A refused address is usually this server's network (NAT64, a
			// VPN or DNS filter), so every other file would be refused too.
			if link.Transient || podcasts.Refused(err) {
				return fetched, err
			}
			continue
		}
		if errors.Is(err, opensubtitles.ErrDownloadRefused) {
			// The search and the login worked, so this may be about the one
			// file. A second one with no download between is about the account.
			if refused++; refused > 1 {
				s.pause(err)
				return fetched, err
			}
			s.Log.Warn("automatic subtitle download refused", "version", c.version, "language", c.lang, "err", err)
			if rerr := s.recordAttempt(ctx, c, "refused"); rerr != nil {
				return fetched, rerr
			}
			continue
		}
		if err != nil {
			if stopsPass(err) {
				s.pause(err)
				return fetched, err
			}
			s.Log.Warn("automatic subtitle fetch failed", "version", c.version, "language", c.lang, "err", err)
			result = "error"
		}
		switch result {
		case "downloaded":
			fetched++
			refused = 0
		case "existing":
			// Someone fetched it after the list was made: done, but it says
			// nothing about whether the provider still gives this account files.
			result = "downloaded"
		}
		if err := s.recordAttempt(ctx, c, result); err != nil {
			return fetched, err
		}
	}
	return fetched, nil
}

// pause holds the automatic fetch after a refusal: of the quota until the
// reset the provider named, otherwise for refusalWait. New credentials need a
// restart, which ends the pause.
func (s *Service) pause(err error) {
	var qe *opensubtitles.QuotaError
	level, msg := slog.LevelWarn, "automatic subtitle fetch paused: OpenSubtitles refused "
	switch {
	case errors.As(err, &qe):
		level, msg = slog.LevelInfo, "automatic subtitle fetch paused: the download quota is used up"
	case errors.Is(err, opensubtitles.ErrRefused):
		msg += "the key or account; check the API key, username and password"
	case errors.Is(err, opensubtitles.ErrDownloadRefused):
		msg += "two downloads; check the account"
	default:
		return
	}
	s.pauseUntil, s.pauseWhy = s.now().Add(refusalWait), err
	if qe != nil && qe.Quota.ResetAt.After(s.now()) {
		s.pauseUntil = qe.Quota.ResetAt
	}
	s.Log.Log(context.Background(), level, msg, "until", s.pauseUntil.UTC().Format(time.RFC3339), "why", err.Error())
}

// missing lists up to 25 versions above the watermark with no full subtitle
// in lang that are due a try.
func (s *Service) missing(ctx context.Context, after int64, lang string) ([]int64, error) {
	rows, err := s.DB.QueryContext(ctx, `SELECT v.id FROM media_versions v
		WHERE v.id > ? AND v.missing_since IS NULL AND v.probe_status = 'ok'
		AND NOT EXISTS (SELECT 1 FROM media_streams st WHERE st.version_id = v.id AND st.kind = 'subtitle'
			AND st.language = ? AND st.is_forced = 0)
		AND NOT EXISTS (SELECT 1 FROM subtitle_fetch_attempts a WHERE a.version_id = v.id AND a.language = ?
			AND (a.done = 1 OR a.next_attempt_at > ?))
		ORDER BY v.id LIMIT 25`, after, lang, lang, s.now().UnixMilli())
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

// stopsPass reports errors that say "not now" rather than "not this file".
func stopsPass(err error) bool {
	var rl *opensubtitles.RateLimitError
	var qe *opensubtitles.QuotaError
	return errors.As(err, &rl) || errors.As(err, &qe) || errors.Is(err, opensubtitles.ErrUnavailable) ||
		errors.Is(err, opensubtitles.ErrRefused) ||
		errors.Is(err, context.Canceled) || errors.Is(err, context.DeadlineExceeded)
}

// autoOne searches strictly (hash and ids only: a title match is too loose to
// accept unseen) and downloads the best result.
func (s *Service) autoOne(ctx context.Context, c candidate) (string, error) {
	t, err := s.target(ctx, c.version)
	if err != nil {
		return "", err
	}
	hits, err := s.search(ctx, t, s.providerLanguages([]string{c.lang}), false, true)
	if err != nil {
		return "", err
	}
	if len(hits) == 0 {
		return "none", nil
	}
	d, err := s.download(ctx, c.version, hits[0], 0)
	if err != nil {
		return "", err
	}
	if d.Existing {
		return "existing", nil
	}
	return "downloaded", nil
}

func (s *Service) recordAttempt(ctx context.Context, c candidate, result string) error {
	now := s.now()
	var attempts int
	err := s.DB.QueryRowContext(ctx, `SELECT attempts FROM subtitle_fetch_attempts WHERE version_id = ? AND language = ?`,
		c.version, c.lang).Scan(&attempts)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return err
	}
	attempts++
	done := result == "downloaded" || attempts >= MaxAutoAttempts
	_, err = s.DB.ExecContext(ctx, `INSERT INTO subtitle_fetch_attempts (version_id, language, attempts, done, last_result, next_attempt_at, updated_at)
		VALUES (?, ?, ?, ?, ?, ?, ?)
		ON CONFLICT (version_id, language) DO UPDATE SET attempts = excluded.attempts, done = excluded.done,
			last_result = excluded.last_result, next_attempt_at = excluded.next_attempt_at, updated_at = excluded.updated_at`,
		c.version, c.lang, attempts, done, result, now.Add(backoff(attempts)).UnixMilli(), now.UnixMilli())
	return err
}
