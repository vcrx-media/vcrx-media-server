package api

import (
	"encoding/json"
	"fmt"
	"net/http"
	"path/filepath"
	"strings"
	"testing"

	"github.com/pete-builds/vcrx-media-server/server/internal/federation"
	"github.com/pete-builds/vcrx-media-server/server/internal/household"
)

// Places in friends' titles: kept on this server, for each person, because on
// the friend's server this whole household is one user.

type placePair struct {
	*peerPair
	t *testing.T
	// lengthMs is the film's length as the player says it, 0 for none.
	lengthMs int64
}

const filmMs = 600_000

func newPlacePair(t *testing.T) placePair {
	t.Helper()
	p := placePair{newPeerPair(t, nil), t, filmMs}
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

func (p placePair) event(tok, session string, ev map[string]any) resp {
	return p.b.do("POST", fmt.Sprintf("/api/v1/peers/%d/playback/sessions/%s/events", p.peerID, session), tok, ev)
}

func (p placePair) says(tok, session string, events ...any) {
	p.t.Helper()
	for i := 0; i < len(events); i += 2 {
		ev := map[string]any{"type": events[i], "position_ms": events[i+1]}
		if p.lengthMs != 0 {
			ev["duration_ms"] = p.lengthMs
		}
		if r := p.event(tok, session, ev); r.code != 204 {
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

// The first stop or error ends what a session has to say about the place, also
// when the friend did not take it and the device says it again: a player that is
// closing can still finish a seek and report from there.
func TestFriendPlaceEndsWithTheFirstStop(t *testing.T) {
	t.Parallel()
	for _, last := range []string{"stop", "error"} {
		p := newPlacePair(t)
		tok := p.b.adminTok
		old, _ := p.opens(tok)
		p.says(tok, old, "start", 0, "progress", 100_000)
		// The friend has ended the session, so it takes no more of it.
		p.exec(p.a, `UPDATE playback_sessions SET state = 'refused' WHERE id = ?`, old)
		tell := func(what string, at int64) {
			t.Helper()
			if r := p.event(tok, old, map[string]any{"type": what, "position_ms": at}); r.code == 204 {
				t.Fatalf("control: the friend took a %s for an ended session", what)
			}
		}
		tell(last, 100_000)
		tell("stop", 180_000)
		p.wants("a stop from elsewhere after the "+last, tok, 100_000)
		s, _ := p.opens(tok)
		p.says(tok, s, "start", 100_000, "stop", 300_000)
		tell("stop", 2_000)
		p.wants("a late stop at the start after the "+last, tok, 300_000)
	}
}

func TestFriendPlaceIsKeptWhenTheFriendDoesNotTakeTheStop(t *testing.T) {
	t.Parallel()
	p := newPlacePair(t)
	s, _ := p.opens(p.b.adminTok)
	p.says(p.b.adminTok, s, "start", 0)
	p.exec(p.a, `UPDATE playback_sessions SET state = 'refused' WHERE id = ?`, s)
	if r := p.event(p.b.adminTok, s, map[string]any{"type": "stop", "position_ms": 100_000}); r.code == 204 {
		t.Fatal("control: the friend took the stop")
	}
	p.wants("kept here", p.b.adminTok, 100_000)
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
	// The TV asks "resume?" with the page's place, and sends that place itself.
	if _, at := p.opens(tok, "version_id", p.a.v1080, "start_position_ms", 400_000); at != 0 {
		t.Errorf("the page's place in a shorter copy starts at %d", at)
	}
	if _, at := p.opens(tok, "version_id", p.a.v1080, "start_position_ms", 410_000); at != 410_000 {
		t.Errorf("a place the viewer chose near the end starts at %d", at)
	}
	p.exec(p.a, `UPDATE media_versions SET duration_ms = 420000`)
	p.wants("the copy there now is over by then", tok, 0)
	// The page was loaded while the longer copy was still there.
	if _, at := p.opens(tok, "start_position_ms", 400_000); at != 0 {
		t.Errorf("an old page's place, over in every copy there is now, starts at %d", at)
	}
	if _, at := p.opens(tok, "start_position_ms", 410_000); at != 410_000 {
		t.Errorf("a place the viewer chose, with only short copies, starts at %d", at)
	}
	p.exec(p.a, `UPDATE media_versions SET duration_ms = ?`, filmMs)
	p.wants("control: the longer copy is back", tok, 400_000)

	p.exec(p.a, `UPDATE items SET year = 1931 WHERE id = ?`, p.a.movieID)
	p.wants("another film under the same id", tok, 0)
	s, _ = p.opens(tok)
	p.says(tok, s, "start", 0, "stop", 50_000)
	p.wants("a place in the new film", tok, 50_000)
}

// A friend may name no length. The player's own then says where the end is, and
// without either no app keeps a place without end.
func TestFriendPlaceWithoutTheFriendsLength(t *testing.T) {
	t.Parallel()
	p := newPlacePair(t)
	tok := p.b.adminTok
	p.exec(p.a, `UPDATE media_versions SET duration_ms = NULL`)
	s, _ := p.opens(tok)
	p.says(tok, s, "start", 0, "stop", 300_000)
	p.wants("halfway", tok, 300_000)
	s, _ = p.opens(tok)
	p.says(tok, s, "start", 300_000, "stop", 590_000)
	p.wants("watched to the end the player knows", tok, 0)
	if n := p.rows(); n != 0 {
		t.Errorf("%d rows kept of a film watched to its end", n)
	}
	for _, length := range []int64{0, -5} {
		p.lengthMs = length
		s, _ = p.opens(tok)
		p.says(tok, s, "start", 0, "stop", int64(1)<<50)
		p.wants(fmt.Sprintf("a week at most, with a length of %d", length), tok, 7*24*3600*1000)
	}
}

// The player may learn the length only at the end, when nothing moves any more.
func TestFriendPlaceGoesWhenTheLengthComesLate(t *testing.T) {
	t.Parallel()
	for what, last := range map[string][]string{"with the stop": {"stop"}, "while it loads": {"buffering", "stop"}, "after a refused event": {"dancing", "stop"}} {
		p := newPlacePair(t)
		tok := p.b.adminTok
		p.exec(p.a, `UPDATE media_versions SET duration_ms = NULL`)
		p.lengthMs = 0
		watch := func() string {
			s, _ := p.opens(tok)
			p.says(tok, s, "start", 0, "progress", 590_000)
			if n := p.rows(); n != 1 {
				t.Fatalf("%s: control: %d places before the length is known", what, n)
			}
			return s
		}
		end := func(s string, lengthMs int64) {
			for _, typ := range last {
				p.event(tok, s, map[string]any{"type": typ, "position_ms": 590_000, "duration_ms": lengthMs})
			}
		}
		end(watch(), 2_000_000)
		if n := p.rows(); n != 1 {
			t.Errorf("%s: %d places, the film goes on for long", what, n)
		}
		end(watch(), filmMs)
		if n := p.rows(); n != 0 {
			t.Errorf("%s: a film that was over kept its place", what)
		}
		// Also when the film is shorter than where the player says it is.
		for _, length := range []int64{filmMs, 500_000} {
			paused := watch()
			s, _ := p.opens(tok)
			p.says(tok, s, "start", 590_000, "stop", 300_000)
			end(paused, length)
			p.wants(what+": a place saved elsewhere since", tok, 300_000)
		}
	}
}

// The friend refuses an event of an unknown kind, so nothing in it counts.
func TestFriendPlaceIgnoresAnUnknownEvent(t *testing.T) {
	t.Parallel()
	p := newPlacePair(t)
	tok := p.b.adminTok
	p.lengthMs = 0
	s, _ := p.opens(tok)
	p.says(tok, s, "start", 0)
	if r := p.event(tok, s, map[string]any{"type": "dancing", "position_ms": 0, "duration_ms": 210_000}); r.code != http.StatusBadRequest {
		t.Fatalf("control: an unknown event answers %d", r.code)
	}
	p.says(tok, s, "stop", 200_000)
	p.wants("its length is not the film's", tok, 200_000)
}

// A trailer is not its film: it neither starts at the film's place nor moves it.
func TestFriendPlaceIsNotATrailers(t *testing.T) {
	t.Parallel()
	b := newFixture(t)
	fp := newFakePeer(t)
	id := linkFake(t, b, fp)
	fp.on("GET /api/v1/items/1", jsonAnswer(map[string]any{"id": 1, "kind": "movie", "title": "The Paper Kite", "genres": []string{},
		"versions": []any{map[string]any{"id": 7, "duration_ms": filmMs}}}))
	var asked map[string]any
	session := 0
	fp.on("POST /api/v1/playback/sessions", func(w http.ResponseWriter, r *http.Request) {
		asked = nil
		_ = json.NewDecoder(r.Body).Decode(&asked)
		session++
		jsonAnswer(map[string]any{"session_id": fmt.Sprintf("%032x", session), "decision": "direct_play", "item_id": 1,
			"version": map[string]any{"id": 7, "duration_ms": filmMs}, "stream": map[string]any{"url": "/x", "protocol": "progressive"},
			"resume_position_ms": asked["start_position_ms"]})(w, r)
	})
	play := func(extra any, at int64) (start any) {
		t.Helper()
		body := map[string]any{"item_id": 1, "capabilities": tclCaps()}
		if extra != nil {
			body["extra_id"] = extra
		}
		if r := b.do("POST", fmt.Sprintf("/api/v1/peers/%d/playback/sessions", id), b.adminTok, body); r.code != 201 {
			t.Fatalf("start: %d %s", r.code, r.body)
		}
		fp.on(fmt.Sprintf("POST /api/v1/playback/sessions/%032x/events", session), func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(204) })
		for _, ev := range []map[string]any{{"type": "start", "position_ms": 0}, {"type": "stop", "position_ms": at}} {
			if r := b.do("POST", fmt.Sprintf("/api/v1/peers/%d/playback/sessions/%032x/events", id, session), b.adminTok, ev); r.code != 204 {
				t.Fatalf("event: %d %s", r.code, r.body)
			}
		}
		return asked["start_position_ms"]
	}
	place := func() (at int64) {
		_ = b.db.QueryRow(`SELECT position_ms FROM peer_places`).Scan(&at)
		return at
	}
	play(nil, 200_000)
	if at := place(); at != 200_000 {
		t.Fatalf("control: the film's place is %d", at)
	}
	if start := play(5, 60_000); start != 0.0 {
		t.Errorf("the trailer starts at %v", start)
	}
	if at := place(); at != 200_000 {
		t.Errorf("after a trailer the film's place is %d", at)
	}
	play(5, 3_000)
	if at := place(); at != 200_000 {
		t.Errorf("after a trailer left at its start the film's place is %d", at)
	}
}

// A link that the friend ends, or that runs out, is over for good, and the
// places go when this server learns of it. A friend who does not answer comes back.
func TestFriendPlacesGoWhenTheFriendEndsTheLink(t *testing.T) {
	t.Parallel()
	for what, tc := range map[string]struct {
		end  func(p placePair)
		code string
		left int
	}{
		"revoked":     {func(p placePair) { p.exec(p.a, `UPDATE device_tokens SET revoked_at = 1 WHERE id = ?`, p.aDevice) }, "peer_unlinked", 0},
		"expired":     {func(p placePair) { p.exec(p.a, `UPDATE device_tokens SET expires_at = 1 WHERE id = ?`, p.aDevice) }, "peer_unlinked", 0},
		"not running": {func(p placePair) { p.aSrv.Close() }, "peer_offline", 2},
	} {
		t.Run(what, func(t *testing.T) {
			t.Parallel()
			p := newPlacePair(t)
			_, tok := p.profile("Robin", map[string]any{"allow_transcode": true})
			for _, who := range []string{tok, p.b.adminTok} {
				s, _ := p.opens(who)
				p.says(who, s, "start", 0, "stop", 200_000)
			}
			still, _ := p.opens(tok)
			p.says(tok, still, "start", 200_000)
			if n := p.rows(); n != 2 {
				t.Fatalf("control: %d places", n)
			}
			tc.end(p)
			// A film that was playing says where it stopped, and so learns of it.
			wantError(t, what, p.event(tok, still, map[string]any{"type": "progress", "position_ms": 250_000}), 502, tc.code)
			if n := p.rows(); n != tc.left {
				t.Errorf("%d places left, want %d", n, tc.left)
			}
			// What was already on its way does not bring one back.
			of := federation.PlaceOf{UserID: 1, PeerID: p.peerID, ItemID: 99, TitleHash: "x"}
			if err := p.b.srv.Peers.SavePlace(t.Context(), of, 100_000, nil); err != nil {
				t.Fatal(err)
			}
			if n := p.rows(); (n > tc.left) != (tc.left > 0) {
				t.Errorf("a late save: %d places", n)
			}
		})
	}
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
