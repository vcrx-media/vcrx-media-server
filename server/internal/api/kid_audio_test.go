package api

import (
	"fmt"
	"net/http"
	"path/filepath"
	"testing"

	"github.com/pete-builds/vcrx-media-server/server/internal/household"
)

// Music and audiobooks carry no rating a kid's ceiling could check, so a
// kid's profile gets no audio library unless an admin ticks one for it
// (Pete, 2026-12-11). Films and shows still follow the ceiling.

// kidFixture is a fixture with household profiles, music and audiobooks.
func kidFixture(t *testing.T) (*fixture, musicIDs, bookIDs) {
	t.Helper()
	f := newFixture(t)
	f.srv.Household = &household.Store{DB: f.db, AvatarDir: filepath.Join(t.TempDir(), "avatars")}
	f.srv.PINs = household.NewLimiter(household.PINWindow)
	f.h = f.srv.Handler()
	return f, withMusic(t, f), withAudiobooks(t, f)
}

// becomeProfile creates a profile with body and returns its id and a token
// for it, switched to from the admin's own session.
func becomeProfile(t *testing.T, f *fixture, body map[string]any) (int64, string) {
	t.Helper()
	r := f.do("POST", "/api/v1/admin/profiles", f.adminTok, body)
	if r.code != http.StatusCreated {
		t.Fatalf("create profile: %d %s", r.code, r.body)
	}
	var p struct{ ID int64 }
	r.json(t, &p)
	return p.ID, switchTo(t, f, p.ID)
}

func switchTo(t *testing.T, f *fixture, id int64) string {
	t.Helper()
	r := f.do("POST", "/api/v1/auth/switch", f.login("pete", "adminpass1"), map[string]any{"user_id": id})
	var out struct{ Token string }
	r.json(t, &out)
	if r.code != http.StatusOK {
		t.Fatalf("switch: %d %s", r.code, r.body)
	}
	return out.Token
}

// audioCodes is what tok gets for an audiobook list, a book file, an album
// and a track file.
func audioCodes(f *fixture, m musicIDs, b bookIDs, tok string) [4]int {
	return [4]int{
		f.do("GET", fmt.Sprintf("/api/v1/audiobooks/libraries/%d/books", b.library), tok, nil).code,
		f.do("GET", fmt.Sprintf("/api/v1/audiobooks/files/%d/file", b.m4bFile), tok, nil).code,
		f.do("GET", fmt.Sprintf("/api/v1/music/albums/%d", m.album), tok, nil).code,
		f.do("GET", fmt.Sprintf("/api/v1/music/tracks/%d/file", m.flac), tok, nil).code,
	}
}

func allLibraries(t *testing.T, f *fixture) []int64 {
	t.Helper()
	rows, err := f.db.Query(`SELECT id FROM libraries`)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = rows.Close() }()
	var libs []int64
	for rows.Next() {
		var id int64
		if err := rows.Scan(&id); err != nil {
			t.Fatal(err)
		}
		libs = append(libs, id)
	}
	if err := rows.Err(); err != nil {
		t.Fatal(err)
	}
	return libs
}

// refused is each route answering 404, as for any library not granted: not
// a sign-in or server failure.
func refused(c [4]int) bool { return c[0] == 404 && c[1] == 404 && c[2] == 404 && c[3] == 404 }
func allowed(c [4]int) bool { return c[0] == 200 && c[1] == 200 && c[2] == 200 && c[3] == 200 }

func TestKidProfileGetsNoAudioByDefault(t *testing.T) {
	t.Parallel()
	f, m, b := kidFixture(t)
	_, kid := becomeProfile(t, f, map[string]any{"name": "Kiddo", "kid": true})
	if c := audioCodes(f, m, b, kid); !refused(c) {
		t.Errorf("a new kid's profile reaches audio: books list, book file, album, track = %v", c)
	}
	// Control: an adult profile made the same way still gets every library.
	_, adult := becomeProfile(t, f, map[string]any{"name": "Grown"})
	if c := audioCodes(f, m, b, adult); !allowed(c) {
		t.Errorf("an adult profile: %v, want all 200", c)
	}
}

// An admin ticks the audio libraries a kid may have, at creation or later.
func TestKidProfileGetsTheAudioAnAdminTicks(t *testing.T) {
	t.Parallel()
	f, m, b := kidFixture(t)
	libs := allLibraries(t, f)
	_, ticked := becomeProfile(t, f, map[string]any{"name": "Ticked", "kid": true, "library_ids": libs})
	if c := audioCodes(f, m, b, ticked); !allowed(c) {
		t.Errorf("a kid whose libraries were all ticked at creation: %v, want all 200", c)
	}
	id, later := becomeProfile(t, f, map[string]any{"name": "Later", "kid": true})
	if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/users/%d/grants", id), f.adminTok, map[string]any{"library_ids": libs}); r.code/100 != 2 {
		t.Fatalf("grant: %d %s", r.code, r.body)
	}
	if c := audioCodes(f, m, b, later); !allowed(c) {
		t.Errorf("a kid ticked for every library later: %v, want all 200", c)
	}
}

// Making an adult's profile a kid's takes its audio away, as if it were new.
func TestProfileTurnedIntoAKidsLosesAudio(t *testing.T) {
	t.Parallel()
	f, m, b := kidFixture(t)
	id, tok := becomeProfile(t, f, map[string]any{"name": "Grown"})
	if c := audioCodes(f, m, b, tok); !allowed(c) {
		t.Fatalf("before: %v", c)
	}
	if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/profiles/%d", id), f.adminTok, map[string]any{"kid": true}); r.code/100 != 2 {
		t.Fatalf("make a kid: %d %s", r.code, r.body)
	}
	// The session already open loses it on its next request.
	if c := audioCodes(f, m, b, tok); !refused(c) {
		t.Errorf("after becoming a kid's profile: %v, want refused", c)
	}
}

// Saying again that a kid's profile is a kid's keeps the audio an admin
// ticked for it: only becoming a kid's takes audio away.
func TestKidStaysTickedWhenMarkedKidAgain(t *testing.T) {
	t.Parallel()
	f, m, b := kidFixture(t)
	id, tok := becomeProfile(t, f, map[string]any{"name": "Kiddo", "kid": true, "library_ids": allLibraries(t, f)})
	if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/profiles/%d", id), f.adminTok, map[string]any{"kid": true}); r.code/100 != 2 {
		t.Fatalf("kid again: %d %s", r.code, r.body)
	}
	if c := audioCodes(f, m, b, tok); !allowed(c) {
		t.Errorf("a ticked kid marked kid again: %v, want all 200", c)
	}
}
