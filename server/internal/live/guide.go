package live

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"slices"
	"strings"
	"time"
)

// Program is a guide entry as clients see it. Times are Unix milliseconds.
type Program struct {
	Start       int64    `json:"start"`
	Stop        int64    `json:"stop"`
	Title       string   `json:"title"`
	SubTitle    *string  `json:"sub_title"`
	Description *string  `json:"description"`
	Categories  []string `json:"categories"`
	Episode     *string  `json:"episode"`
	// HasArt is artwork in the guide for it, which
	// GET /live/channels/{id}/art?start={start} serves; its link stays here.
	HasArt bool `json:"has_art"`
}

// ChannelGuide is one channel's programmes in a window.
type ChannelGuide struct {
	Channel
	Programs []Program `json:"programs"`
}

// The guide keeps programmes from a day ago to 14 days ahead, and at most
// maxPrograms from one read.
const (
	guideKeepBehind = 24 * time.Hour
	guideKeepAhead  = 14 * 24 * time.Hour
	maxPrograms     = 200000
	// MaxGuideWindow is the longest span one guide request may ask for.
	MaxGuideWindow = 24 * time.Hour
	// MaxGuideChannels is the most channels one guide request may name.
	MaxGuideChannels = 100
)

// DefaultGuideInterval is how often guides are read when vcrx.yaml does not say.
const DefaultGuideInterval = 6 * time.Hour

type guideRow struct {
	channelID int64
	p         Programme
}

// guideOf is a source's guide location ("" for none) and where the source comes from.
func (s *Store) guideOf(ctx context.Context, sourceID int64) (loc, origin string, err error) {
	var url sql.NullString
	err = s.DB.QueryRowContext(ctx, `SELECT guide_url, origin FROM live_sources WHERE id = ?`, sourceID).Scan(&url, &origin)
	if errors.Is(err, sql.ErrNoRows) {
		return "", "", ErrNotFound
	}
	return url.String, origin, err
}

// guideTargets are a source's channels by lowercased tvg-id and by
// lowercased name, for matching a guide to them.
func (s *Store) guideTargets(ctx context.Context, sourceID int64) (byTvg, byName map[string]int64, err error) {
	rows, err := s.DB.QueryContext(ctx, `SELECT id, tvg_id, name FROM channels WHERE source_id = ? AND gone = 0`, sourceID)
	if err != nil {
		return nil, nil, err
	}
	defer func() { _ = rows.Close() }()
	byTvg, byName = map[string]int64{}, map[string]int64{}
	for rows.Next() {
		var id int64
		var tvg sql.NullString
		var name string
		if err := rows.Scan(&id, &tvg, &name); err != nil {
			return nil, nil, err
		}
		if tvg.Valid && tvg.String != "" {
			byTvg[strings.ToLower(tvg.String)] = id
		}
		if _, dup := byName[strings.ToLower(name)]; !dup {
			byName[strings.ToLower(name)] = id
		}
	}
	return byTvg, byName, rows.Err()
}

// syncGuide replaces a source's programmes with a fresh read.
func (s *Store) syncGuide(ctx context.Context, sourceID int64, rows []guideRow, truncated bool) error {
	tx, err := s.DB.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	if _, err := tx.ExecContext(ctx, `DELETE FROM programs WHERE channel_id IN (SELECT id FROM channels WHERE source_id = ?)`, sourceID); err != nil {
		return err
	}
	stmt, err := tx.PrepareContext(ctx, `INSERT INTO programs (channel_id, start_ms, stop_ms, title, sub_title, description, categories, episode, icon_url)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`)
	if err != nil {
		return err
	}
	defer func() { _ = stmt.Close() }()
	for _, r := range rows {
		cats, _ := json.Marshal(nonNilStrings(r.p.Categories))
		if _, err := stmt.ExecContext(ctx, r.channelID, r.p.Start.UnixMilli(), r.p.Stop.UnixMilli(), r.p.Title, null(r.p.SubTitle),
			null(r.p.Desc), string(cats), null(r.p.Episode), null(r.p.Icon)); err != nil {
			return err
		}
	}
	var msg any
	if truncated {
		msg = fmt.Sprintf("the guide lists more than %d programmes for these channels; only the first %d were kept", maxPrograms, maxPrograms)
	}
	if _, err := tx.ExecContext(ctx, `UPDATE live_sources SET guide_refreshed_at = ?, guide_error = ?, program_count = ? WHERE id = ?`,
		s.now(), msg, len(rows), sourceID); err != nil {
		return err
	}
	return tx.Commit()
}

func (s *Store) guideFailed(ctx context.Context, sourceID int64, msg string) error {
	ctx, cancel := recordContext(ctx)
	defer cancel()
	_, err := s.DB.ExecContext(ctx, `UPDATE live_sources SET guide_error = ? WHERE id = ? AND guide_url IS NOT NULL`, clip(msg), sourceID)
	return err
}

// guideStamp is a source's guide link and when its guide was last read, as
// one string: what guideFailedIf checks has not moved on.
func (s *Store) guideStamp(ctx context.Context, sourceID int64) (string, error) {
	ctx, cancel := recordContext(ctx)
	defer cancel()
	var stamp string
	err := s.DB.QueryRowContext(ctx, `SELECT COALESCE(guide_url, '') || '|' || COALESCE(guide_refreshed_at, '') FROM live_sources WHERE id = ?`,
		sourceID).Scan(&stamp)
	return stamp, err
}

// guideFailedIf is guideFailed, written only while the guide's link and
// last read are still stamp: an edit or a read that landed since keeps its
// own status.
func (s *Store) guideFailedIf(ctx context.Context, sourceID int64, stamp, msg string) error {
	ctx, cancel := recordContext(ctx)
	defer cancel()
	_, err := s.DB.ExecContext(ctx, `UPDATE live_sources SET guide_error = ? WHERE id = ? AND guide_url IS NOT NULL
		AND COALESCE(guide_url, '') || '|' || COALESCE(guide_refreshed_at, '') = ?`, clip(msg), sourceID, stamp)
	return err
}

// errNoProgrammes is a guide read with no programme for any of the source's
// channels in the kept window (a stale guide, an empty one, or another
// lineup's). The source keeps whatever guide it had.
var errNoProgrammes = errors.New("the guide has no programme for these channels from a day ago to two weeks ahead (empty, out of date, or for another lineup), so this read was not used; the source keeps the guide it had")

// errTooManyPrograms stops a read that has kept maxPrograms already.
var errTooManyPrograms = errors.New("too many programmes")

// RefreshGuide reads one source's guide, if it has one, into the programs
// table, on schedule. A failure is recorded on the source and leaves the
// guide as it was.
func (r *Refresher) RefreshGuide(ctx context.Context, sourceID int64) error {
	return r.refreshGuide(ctx, sourceID, false)
}

// Guide shrink guard (#202): a scheduled read that keeps under a tenth of the
// source's last programme count, when that was at least guideShrinkFloor, is
// refused. One matching programme would otherwise replace a full guide. A
// read the admin asks for (Refresh, or saving a provider) is taken as it is.
const guideShrinkFloor = 200

// refreshGuide is RefreshGuide; byAdmin takes a read the shrink guard would refuse.
func (r *Refresher) refreshGuide(ctx context.Context, sourceID int64, byAdmin bool) error {
	// What the guide was when this attempt began, so a timeout written
	// without the hold never lands on a newer edit or read (#189).
	before, _ := r.Store.guideStamp(ctx, sourceID)
	release, err := r.hold(ctx, sourceID)
	if err == nil && ctx.Err() != nil {
		release()
		err = ctx.Err()
	}
	if err != nil {
		if errors.Is(err, context.DeadlineExceeded) {
			// A save that ran out of time on the playlist: say so, rather
			// than leave the guide looking read.
			_ = r.Store.guideFailedIf(ctx, sourceID, before, "the guide was not read: time ran out first; it is read again on schedule")
		}
		return err
	}
	defer release()
	loc, origin, err := r.Store.guideOf(ctx, sourceID)
	if err != nil || loc == "" {
		return err
	}
	byTvg, byName, err := r.Store.guideTargets(ctx, sourceID)
	if err != nil {
		return err
	}
	body, err := r.open(ctx, loc, "guide", origin == OriginAdmin)
	if err != nil {
		_ = r.Store.guideFailed(ctx, sourceID, err.Error())
		return err
	}
	defer func() { _ = body.Close() }()

	now := time.Now()
	if r.Store.Now != nil {
		now = r.Store.Now()
	}
	from, to := now.Add(-guideKeepBehind), now.Add(guideKeepAhead)
	// A guide channel maps to one of ours by its id (our tvg-id), else by one
	// of its display names (our channel name).
	guideTo := map[string]int64{}
	onChannel := func(gc GuideChannel) {
		if id, ok := byTvg[strings.ToLower(gc.ID)]; ok {
			guideTo[gc.ID] = id
			return
		}
		for _, n := range gc.Names {
			if id, ok := byName[strings.ToLower(n)]; ok {
				guideTo[gc.ID] = id
				return
			}
		}
	}
	var rows []guideRow
	truncated := false
	onProgramme := func(p Programme) error {
		id, ok := guideTo[p.Channel]
		if !ok {
			// A guide without <channel> entries: its programmes name tvg-ids directly.
			if id, ok = byTvg[strings.ToLower(p.Channel)]; !ok {
				return nil
			}
		}
		if !p.Stop.After(from) || !p.Start.Before(to) {
			return nil
		}
		if len(rows) == maxPrograms {
			truncated = true
			return errTooManyPrograms
		}
		rows = append(rows, guideRow{channelID: id, p: p})
		return nil
	}
	err = ParseXMLTV(body, onChannel, onProgramme)
	if err != nil && !errors.Is(err, errTooManyPrograms) {
		err = guideReadError(err)
	} else if len(rows) == 0 {
		// Nothing for any of our channels: an empty answer, or a guide for
		// another lineup. Taking it would blank the guide and call it fresh.
		err = errNoProgrammes
	} else if err = r.guideShrinkCheck(ctx, sourceID, len(rows), byAdmin); err == nil {
		return r.Store.syncGuide(ctx, sourceID, rows, truncated)
	}
	_ = r.Store.guideFailed(ctx, sourceID, err.Error())
	return err
}

// guideShrinkCheck refuses a scheduled read of n programmes that keeps under
// a tenth of the source's last count of at least guideShrinkFloor.
func (r *Refresher) guideShrinkCheck(ctx context.Context, sourceID int64, n int, byAdmin bool) error {
	if byAdmin {
		return nil
	}
	var before int
	if err := r.Store.DB.QueryRowContext(ctx, `SELECT program_count FROM live_sources WHERE id = ?`, sourceID).Scan(&before); err != nil {
		return err
	}
	if before >= guideShrinkFloor && n*10 < before {
		return fmt.Errorf("the guide lists only %d of the %d programmes it had, so this read was not used (a lapsed account often looks like this); "+
			"the source keeps its guide. To take the shorter guide, press Refresh in Settings", n, before)
	}
	return nil
}

// open reads a playlist or guide location: a file the admin named, or a URL
// fetched with a bare GET (no cookies, no credentials beyond what the URL
// itself carries). what names it in errors, which never repeat the URL.
// confined is a provider added in Settings, whose file must lie under
// FileRoots (vcrx.yaml's are the operator's own).
func (r *Refresher) open(ctx context.Context, loc, what string, confined bool) (io.ReadCloser, error) {
	if !isURL(loc) {
		if confined {
			return r.openConfined(loc, what)
		}
		f, err := os.Open(loc) //nolint:gosec // the admin names this file in vcrx.yaml
		if err != nil {
			return nil, fmt.Errorf("open the %s file: %w", what, err)
		}
		return f, nil
	}
	client := r.Playlists
	if client == nil {
		client = &http.Client{Timeout: 5 * time.Minute}
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, loc, nil)
	if err != nil {
		return nil, fmt.Errorf("the %s URL is not valid", what)
	}
	resp, err := client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("could not download the %s: %s", what, redact(err))
	}
	if resp.StatusCode != http.StatusOK {
		_ = resp.Body.Close()
		return nil, fmt.Errorf("the %s server answered %s", what, resp.Status)
	}
	return resp.Body, nil
}

// NowNext adds each channel's programme on now and the one after it. It asks
// channel by channel, through programs_by_channel, so of a guide of two weeks
// it reads only what has ended and is still kept, about a day, and the two
// programmes after that.
func (s *Store) NowNext(ctx context.Context, channels []Channel) error {
	if len(channels) == 0 {
		return nil
	}
	byID := map[int64]*Channel{}
	for i := range channels {
		channels[i].Now, channels[i].Next = nil, nil // what an earlier call found
		byID[channels[i].ID] = &channels[i]
	}
	now := s.now()
	// CROSS JOIN keeps channels first: SQLite would else be free to read every
	// programme and look its channel up.
	rows, err := s.DB.QueryContext(ctx, `SELECT p.channel_id, 0, p.start_ms, p.stop_ms, p.title, p.sub_title, p.description, p.categories, p.episode,
			p.icon_url IS NOT NULL
		FROM channels c CROSS JOIN programs p ON p.id IN (
			SELECT id FROM programs WHERE channel_id = c.id AND stop_ms > ? ORDER BY start_ms, id LIMIT 2)
		WHERE c.enabled = 1 AND c.gone = 0
		ORDER BY p.channel_id, p.start_ms, p.id`, now)
	if err != nil {
		return err
	}
	defer func() { _ = rows.Close() }()
	for rows.Next() {
		var chID int64
		var rn int
		p, err := scanProgram(rows, &chID, &rn)
		if err != nil {
			return err
		}
		c := byID[chID]
		switch {
		case c == nil:
		case c.Now == nil && c.Next == nil && p.Start <= now:
			c.Now = &p
		case c.Next == nil:
			// The first programme still ahead (nothing on now) is next.
			c.Next = &p
		}
	}
	return rows.Err()
}

// Guide lists, for each channel a viewer may watch, the programmes that
// overlap [from, to). Without the grant it is empty. only, when given,
// narrows it to those channel ids, still in channel order; an id the viewer
// may not see is left out.
func (s *Store) Guide(ctx context.Context, allowed bool, from, to time.Time, only ...int64) ([]ChannelGuide, error) {
	channels, err := s.Channels(ctx, allowed)
	if len(only) > 0 {
		channels = slices.DeleteFunc(channels, func(c Channel) bool { return !slices.Contains(only, c.ID) })
	}
	if err != nil || len(channels) == 0 {
		return []ChannelGuide{}, err
	}
	out := make([]ChannelGuide, len(channels))
	idx := map[int64]int{}
	for i, c := range channels {
		out[i] = ChannelGuide{Channel: c, Programs: []Program{}}
		idx[c.ID] = i
	}
	where := `c.enabled = 1 AND c.gone = 0 AND p.stop_ms > ? AND p.start_ms < ?`
	args := []any{from.UnixMilli(), to.UnixMilli()}
	if len(only) > 0 {
		where += ` AND p.channel_id IN (?` + strings.Repeat(`, ?`, len(only)-1) + `)`
		for _, id := range only {
			args = append(args, id)
		}
	}
	rows, err := s.DB.QueryContext(ctx, `SELECT p.channel_id, 0, p.start_ms, p.stop_ms, p.title, p.sub_title, p.description, p.categories, p.episode,
			p.icon_url IS NOT NULL
		FROM programs p JOIN channels c ON c.id = p.channel_id
		WHERE `+where+`
		ORDER BY p.channel_id, p.start_ms`, args...)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	for rows.Next() {
		var chID int64
		var rn int
		p, err := scanProgram(rows, &chID, &rn)
		if err != nil {
			return nil, err
		}
		if i, ok := idx[chID]; ok {
			out[i].Programs = append(out[i].Programs, p)
		}
	}
	return out, rows.Err()
}

// ProgramArt is the artwork link of the programme on a channel that starts
// at start (Unix milliseconds), for a viewer who may watch the channel. It is
// for Art to fetch and never sent to a client. ErrNotFound for anything else.
func (s *Store) ProgramArt(ctx context.Context, channelID, start int64, allowed bool) (string, error) {
	if !allowed {
		return "", ErrNotFound
	}
	var loc string
	err := s.DB.QueryRowContext(ctx, `SELECT p.icon_url FROM programs p JOIN channels c ON c.id = p.channel_id
		WHERE p.channel_id = ? AND p.start_ms = ? AND p.icon_url IS NOT NULL AND c.enabled = 1 AND c.gone = 0 LIMIT 1`,
		channelID, start).Scan(&loc)
	if errors.Is(err, sql.ErrNoRows) {
		return "", ErrNotFound
	}
	return loc, err
}

func scanProgram(rows *sql.Rows, chID *int64, rn *int) (Program, error) {
	var p Program
	var sub, desc, ep sql.NullString
	var cats string
	if err := rows.Scan(chID, rn, &p.Start, &p.Stop, &p.Title, &sub, &desc, &cats, &ep, &p.HasArt); err != nil {
		return p, err
	}
	p.SubTitle, p.Description, p.Episode = ptr(sub), ptr(desc), ptr(ep)
	if err := json.Unmarshal([]byte(cats), &p.Categories); err != nil || p.Categories == nil {
		p.Categories = []string{}
	}
	return p, nil
}

func nonNilStrings(s []string) []string {
	if s == nil {
		return []string{}
	}
	return s
}
