package api

import (
	"fmt"
	"net/http"
	"path/filepath"
	"strings"
	"testing"

	"github.com/pete-builds/vcrx-media-server/server/internal/household"
)

// Places in friends' titles: kept on this server, for each person, because on
// the friend's server this whole household is one user.

type placePair struct {
	*peerPair
	t *testing.T
}

const filmMs = 600_000

func newPlacePair(t *testing.T) placePair {
	t.Helper()
	p := placePair{newPeerPair(t, nil), t}
	p.exec(p.a, `UPDATE media_versions SET duration_ms = ?`, filmMs)
	p.b.srv.Household = &household.Store{DB: p.b.db, AvatarDir: filepath.Join(t.TempDir(), "avatars")}
	p.b.srv.PINs = household.NewLimiter(household.PINWindow)
	return p
}

func (p placePair) exec(f *fixture, q string, args ...any) {
	p.t.Helper()
	if _, err := f.db.Exec(q, args...); err != nil {
		p.t.Fatal(err)
	}
}

// profile adds one with this policy, and returns its id and sign-in.
func (p placePair) profile(name string, pol map[string]any) (int64, string) {
	p.t.Helper()
	r := p.b.do("POST", "/api/v1/admin/profiles", p.b.adminTok, map[string]any{"name": name})
	var pr struct{ ID int64 }
	r.json(p.t, &pr)
	if r := p.b.do("PUT", fmt.Sprintf("/api/v1/admin/users/%d/policy", pr.ID), p.b.adminTok, pol); r.code != 204 {
		p.t.Fatalf("policy: %d %s", r.code, r.body)
	}
	r = p.b.do("POST", "/api/v1/auth/switch", p.b.login("pete", "adminpass1"), map[string]any{"user_id": pr.ID})
	var out struct{ Token string }
	r.json(p.t, &out)
	return pr.ID, out.Token
}

// opens starts the film, and says where it would resume.
func (p placePair) opens(tok string, more ...any) (string, int64) {
	p.t.Helper()
	body := map[string]any{"item_id": p.a.movieID, "capabilities": tclCaps()}
	for i := 0; i < len(more); i += 2 {
		body[more[i].(string)] = more[i+1]
	}
	_, r := p.start(tok, body)
	if r.code != 201 {
		p.t.Fatalf("start: %d %s", r.code, r.body)
	}
	var s struct {
		SessionID string `json:"session_id"`
		At        int64  `json:"resume_position_ms"`
	}
	r.json(p.t, &s)
	return s.SessionID, s.At
}

func (p placePair) says(tok, session string, events ...any) {
	p.t.Helper()
	for i := 0; i < len(events); i += 2 {
		r := p.b.do("POST", fmt.Sprintf("/api/v1/peers/%d/playback/sessions/%s/events", p.peerID, session), tok,
			map[string]any{"type": events[i], "position_ms": events[i+1], "duration_ms": filmMs})
		if r.code != 204 {
			p.t.Fatalf("%v: %d %s", events[i], r.code, r.body)
		}
	}
}

// page is the place the film's page tells: 0 when it names none.
func (p placePair) page(tok string) int64 {
	p.t.Helper()
	r := p.b.do("GET", fmt.Sprintf("/api/v1/peers/%d/items/%d", p.peerID, p.a.movieID), tok, nil)
	var d struct {
		Watch struct {
			PositionMs int64 `json:"position_ms"`
		}
	}
	r.json(p.t, &d)
	if r.code != 200 {
		p.t.Fatalf("page: %d %s", r.code, r.body)
	}
	return d.Watch.PositionMs
}

// wants checks the page and a start without a place.
func (p placePair) wants(what, tok string, at int64) {
	p.t.Helper()
	page := p.page(tok)
	if _, start := p.opens(tok); page != at || start != at {
		p.t.Errorf("%s: the page says %d and playback starts at %d, want %d", what, page, start, at)
	}
}

func (p placePair) rows() (n int) {
	p.t.Helper()
	if err := p.b.db.QueryRow(`SELECT COUNT(*) FROM peer_places`).Scan(&n); err != nil {
		p.t.Fatal(err)
	}
	return n
}

func TestFriendPlaceIsEachPersonsOwn(t *testing.T) {
	t.Parallel()
	p := newPlacePair(t)
	_, other := p.profile("Robin", map[string]any{"allow_transcode": true})
	p.wants("nothing watched", p.b.adminTok, 0)

	s, _ := p.opens(p.b.adminTok)
	p.says(p.b.adminTok, s, "start", 0, "progress", 200_000, "stop", 240_000)
	p.wants("the one who watched", p.b.adminTok, 240_000)
	p.wants("somebody else", other, 0)

	s, _ = p.opens(other)
	p.says(other, s, "start", 0, "stop", 90_000)
	p.wants("the second person", other, 90_000)
	p.wants("the first, after the second", p.b.adminTok, 240_000)
	if _, at := p.opens(p.b.adminTok, "start_position_ms", 0); at != 0 {
		t.Errorf("asked for the beginning, got %d", at)
	}
}

func TestFriendPlaceFollowsTheRulesOfOwnTitles(t *testing.T) {
	t.Parallel()
	p := newPlacePair(t)
	tok := p.b.adminTok
	s, _ := p.opens(tok)
	p.says(tok, s, "seek", 300_000, "stop", 300_000)
	p.wants("opened and closed, never played", tok, 0)

	s, _ = p.opens(tok)
	p.says(tok, s, "start", 0, "stop", 9_000)
	p.wants("nine seconds are not worth it", tok, 0)

	paused, _ := p.opens(tok)
	p.says(tok, paused, "start", 0, "pause", 120_000)
	s, _ = p.opens(tok)
	p.says(tok, s, "start", 120_000, "stop", 580_000)
	p.wants("watched to its end", tok, 0)
	if n := p.rows(); n != 0 {
		t.Errorf("%d rows kept of a film watched to its end", n)
	}
	p.says(tok, paused, "stop", 120_000)
	p.wants("a paused device closed after the film was finished", tok, 0)

	s, _ = p.opens(tok)
	p.says(tok, s, "start", 0, "stop", 60_000)
	p.wants("watched again", tok, 60_000)
	s, _ = p.opens(tok, "start_position_ms", 0)
	p.says(tok, s, "start", 0, "stop", 9_000)
	p.wants("begun again and left in the first seconds", tok, 0)
}

// The database is not a list of what a person watched.
func TestFriendPlaceKeepsNoTitle(t *testing.T) {
	t.Parallel()
	p := newPlacePair(t)
	s, _ := p.opens(p.b.adminTok)
	p.says(p.b.adminTok, s, "start", 0, "stop", 200_000)
	var all string
	if err := p.b.db.QueryRow(`SELECT json_array(user_id, peer_id, item_id, title_hash, position_ms) FROM peer_places`).Scan(&all); err != nil {
		t.Fatal(err)
	}
	var columns string
	if err := p.b.db.QueryRow(`SELECT group_concat(name) FROM pragma_table_info('peer_places')`).Scan(&columns); err != nil {
		t.Fatal(err)
	}
	if strings.Contains(all, "Harbor") || columns != "user_id,peer_id,item_id,title_hash,position_ms" {
		t.Errorf("kept %s in %s", all, columns)
	}
}

// A stop that a device sends again, because the friend did not answer, must not
// undo what was watched since.
func TestFriendPlaceIsNotSetBackByARepeatedStop(t *testing.T) {
	t.Parallel()
	p := newPlacePair(t)
	tok := p.b.adminTok
	old, _ := p.opens(tok)
	p.says(tok, old, "start", 0, "progress", 50_000)
	p.exec(p.a, `UPDATE device_tokens SET revoked_at = 1 WHERE id = ?`, p.aDevice)
	stop := func() int {
		return p.b.do("POST", fmt.Sprintf("/api/v1/peers/%d/playback/sessions/%s/events", p.peerID, old), tok,
			map[string]any{"type": "stop", "position_ms": 100_000}).code
	}
	if code := stop(); code == 204 {
		t.Fatal("control: the friend took a stop from a revoked server")
	}
	p.exec(p.a, `UPDATE device_tokens SET revoked_at = NULL WHERE id = ?`, p.aDevice)
	p.exec(p.b, `UPDATE peers SET state = 'online'`)
	p.wants("kept although the friend did not take it", tok, 100_000)
	s, _ := p.opens(tok)
	p.says(tok, s, "start", 100_000, "stop", 300_000)
	stop()
	p.wants("the stop came again", tok, 300_000)
}

func TestFriendPlaceIsOnlyForTheSameTitle(t *testing.T) {
	t.Parallel()
	p := newPlacePair(t)
	tok := p.b.adminTok
	s, _ := p.opens(tok)
	p.says(tok, s, "start", 0, "stop", 400_000)
	p.wants("control", tok, 400_000)

	p.exec(p.a, `UPDATE media_versions SET duration_ms = 420000 WHERE id = ?`, p.a.v1080)
	if _, at := p.opens(tok, "version_id", p.a.v1080); at != 0 {
		t.Errorf("a shorter copy, over by then, starts at %d", at)
	}
	if _, at := p.opens(tok, "version_id", p.a.v4k); at != 400_000 {
		t.Errorf("control: the long copy starts at %d", at)
	}
	p.exec(p.a, `UPDATE media_versions SET duration_ms = 420000`)
	p.wants("the copy there now is over by then", tok, 0)
	p.exec(p.a, `UPDATE media_versions SET duration_ms = ?`, filmMs)
	p.wants("control: the longer copy is back", tok, 400_000)

	p.exec(p.a, `UPDATE items SET year = 1931 WHERE id = ?`, p.a.movieID)
	p.wants("another film under the same id", tok, 0)
	s, _ = p.opens(tok)
	p.says(tok, s, "start", 0, "stop", 50_000)
	p.wants("a place in the new film", tok, 50_000)
}

// A friend that names no length lets no app keep a place without end.
func TestFriendPlaceIsBoundedWithoutALength(t *testing.T) {
	t.Parallel()
	p := newPlacePair(t)
	p.exec(p.a, `UPDATE media_versions SET duration_ms = NULL`)
	s, _ := p.opens(p.b.adminTok)
	p.says(p.b.adminTok, s, "start", 0, "stop", int64(1)<<50)
	p.wants("a week at most", p.b.adminTok, 7*24*3600*1000)
}

func TestFriendPlaceIsHiddenWithItsTitle(t *testing.T) {
	t.Parallel()
	p := newPlacePair(t)
	kid, tok := p.profile("Kit", map[string]any{"max_content_rating": "PG-13", "allow_transcode": true})
	s, _ := p.opens(tok)
	p.says(tok, s, "start", 0, "stop", 200_000)
	p.wants("a title the kid may see", tok, 200_000)
	if r := p.b.do("PUT", fmt.Sprintf("/api/v1/admin/users/%d/policy", kid), p.b.adminTok, map[string]any{"max_content_rating": "G"}); r.code != 204 {
		t.Fatalf("policy: %d", r.code)
	}
	r := p.b.do("GET", fmt.Sprintf("/api/v1/peers/%d/items/%d", p.peerID, p.a.movieID), tok, nil)
	_, start := p.start(tok, map[string]any{"item_id": p.a.movieID, "capabilities": tclCaps()})
	if r.code != http.StatusNotFound || start.code != http.StatusNotFound || strings.Contains(string(r.body)+string(start.body), "200000") {
		t.Errorf("a hidden title: page %d %s, start %d %s", r.code, r.body, start.code, start.body)
	}
}

// Nothing in VCRX deletes a person today; the row must go with one all the same.
func TestFriendPlacesGoWithThePersonAndTheLink(t *testing.T) {
	t.Parallel()
	p := newPlacePair(t)
	profile, tok := p.profile("Robin", map[string]any{"allow_transcode": true})
	p.exec(p.b, `UPDATE users SET household = 1 WHERE username = 'friend'`)
	account := p.b.login("friend", "friendpass1")
	for _, who := range []string{tok, account, p.b.adminTok} {
		s, _ := p.opens(who)
		p.says(who, s, "start", 0, "stop", 200_000)
	}
	if n := p.rows(); n != 3 {
		t.Fatalf("control: %d places, want 3", n)
	}
	p.exec(p.b, `DELETE FROM users WHERE id = ?`, profile)
	if n := p.rows(); n != 2 {
		t.Errorf("after the profile: %d places, want 2", n)
	}
	p.exec(p.b, `DELETE FROM users WHERE username = 'friend'`)
	if n := p.rows(); n != 1 {
		t.Errorf("after the account: %d places, want 1", n)
	}
	if r := p.b.do("DELETE", fmt.Sprintf("/api/v1/admin/peers/%d", p.peerID), p.b.adminTok, nil); r.code >= 300 {
		t.Fatalf("unlink: %d %s", r.code, r.body)
	}
	if n := p.rows(); n != 0 {
		t.Errorf("after the link: %d places, want none", n)
	}
}
