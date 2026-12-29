package api

import (
	"fmt"
	"strings"
	"testing"
)

type picksAnswer struct {
	Seed  int64
	Picks []struct {
		Item struct {
			ID    int64
			Title string
		}
		Episode *struct{ ID int64 }
		Reasons []struct{ Text string }
	}
	Empty string
}

func (a picksAnswer) titles() string {
	var out []string
	for _, p := range a.Picks {
		out = append(out, p.Item.Title)
	}
	return strings.Join(out, ",")
}

func (f *fixture) askPicks(tok string, body map[string]any) picksAnswer {
	f.t.Helper()
	r := f.do("POST", "/api/v1/picks", tok, body)
	if r.code != 200 {
		f.t.Fatalf("picks %v: %d %s", body, r.code, r.body)
	}
	var out picksAnswer
	r.json(f.t, &out)
	return out
}

type picksOptionsAnswer struct {
	People  []struct{ Name string }
	Sharing *struct {
		On        bool
		CanChange bool `json:"can_change"`
	}
}

func (f *fixture) picksOptions(tok string) picksOptionsAnswer {
	f.t.Helper()
	r := f.do("GET", "/api/v1/picks/options", tok, nil)
	if r.code != 200 {
		f.t.Fatalf("options: %d %s", r.code, r.body)
	}
	var out picksOptionsAnswer
	r.json(f.t, &out)
	return out
}

// Being included is off until the person turns it on, a kid's profile's is the
// admin's to turn on, and everyone who may not be included gets one answer.
func TestSharedPicksAreOptIn(t *testing.T) {
	t.Parallel()
	f := newHouseholdFixture(t)
	with := func(ids ...int64) map[string]any { return map[string]any{"with": ids, "kind": "movie", "limit": 12} }
	ask := func(tok string, ids ...int64) resp { return f.do("POST", "/api/v1/picks", tok, with(ids...)) }
	friend := mustUserID(t, f.fixture, "friend")

	if o := f.picksOptions(f.adminTok); len(o.People) != 0 || o.Sharing == nil || o.Sharing.On || !o.Sharing.CanChange {
		t.Fatalf("a new household: %+v, want nobody to include and sharing off", o)
	}
	refused := ask(f.adminTok, f.sam)
	wantError(t, "Sam, not asked", refused, 403, "not_sharing")
	for what, id := range map[string]int64{"nobody": 999, "a friend outside the household": friend, "a kid": f.robin} {
		if r := ask(f.adminTok, id); r.code != refused.code || string(r.body) != string(refused.body) {
			t.Errorf("%s: %d %s, which tells them apart from Sam", what, r.code, r.body)
		}
	}
	// An admin cannot turn it on for Sam, only for the kid.
	wantError(t, "the admin for Sam", f.do("PUT", fmt.Sprintf("/api/v1/admin/profiles/%d", f.sam), f.adminTok, map[string]any{"shared_picks": true}), 400, "bad_request")
	if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/profiles/%d", f.robin), f.adminTok, map[string]any{"shared_picks": true}); r.code != 204 {
		t.Fatalf("the admin for Robin: %d %s", r.code, r.body)
	}
	if got := f.askPicks(f.adminTok, with()).titles(); !strings.Contains(got, "Night Film") {
		t.Fatalf("control: the admin alone gets %q, want the R film too", got)
	}
	if got := f.askPicks(f.adminTok, with(f.robin)).titles(); got != "The Film" {
		t.Errorf("with Robin (PG): %q, want only The Film", got)
	}

	// Kept picks asked about again go by the rules as they are now.
	kept := with(f.robin)
	kept["only"] = []int64{}
	for _, p := range f.askPicks(f.adminTok, with()).Picks {
		kept["only"] = append(kept["only"].([]int64), p.Item.ID)
	}
	if got := f.askPicks(f.adminTok, kept).titles(); got != "The Film" {
		t.Errorf("asked again with Robin: %q, want only The Film", got)
	}

	samTok := tokenOf(t, f.switchTo(f.adminTok, f.sam, map[string]any{"pin": "2468"}))
	if r := f.do("PUT", "/api/v1/me/shared-picks", samTok, map[string]any{"shared": true}); r.code != 204 {
		t.Fatalf("Sam turns it on: %d %s", r.code, r.body)
	}
	wantError(t, "neither on nor off", f.do("PUT", "/api/v1/me/shared-picks", samTok, map[string]any{}), 400, "bad_request")
	robinTok := tokenOf(t, f.switchTo(samTok, f.robin, nil))
	wantError(t, "Robin decides alone", f.do("PUT", "/api/v1/me/shared-picks", robinTok, map[string]any{"shared": false}), 403, "ask_admin")
	if o := f.picksOptions(robinTok); len(o.People) != 1 || o.People[0].Name != "Sam" || o.Sharing.CanChange {
		t.Errorf("Robin's options: %+v, want Sam to include and no say over sharing", o)
	}
	// Robin with Sam still gets nothing above PG.
	if got := f.askPicks(robinTok, with(f.sam)).titles(); got != "The Film" {
		t.Errorf("Robin with Sam: %q", got)
	}

	// No longer a kid, Robin decides anew; out of the household, so does Sam.
	pete := tokenOf(t, f.switchTo(robinTok, mustUserID(t, f.fixture, "pete"), map[string]any{"password": "adminpass1"}))
	for id, change := range map[int64]map[string]any{f.robin: {"kid": false}, f.sam: {"household": false}} {
		if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/profiles/%d", id), pete, change); r.code != 204 {
			t.Fatalf("%v: %d %s", change, r.code, r.body)
		}
	}
	if r := f.do("PUT", fmt.Sprintf("/api/v1/admin/profiles/%d", f.sam), pete, map[string]any{"household": true}); r.code != 204 {
		t.Fatal(r.code)
	}
	if o := f.picksOptions(pete); len(o.People) != 0 {
		t.Errorf("after both changed: %+v, want nobody", o.People)
	}
}

// An account outside the household, an invited device and a linked server pick
// from what they may see, and get nothing of the household: no people, nobody
// to include, no sharing.
func TestPicksOutsideTheHousehold(t *testing.T) {
	t.Parallel()
	f := newHouseholdFixture(t)
	if r := f.do("PUT", "/api/v1/me/shared-picks", f.adminTok, map[string]any{"shared": true}); r.code != 204 {
		t.Fatal(r.code)
	}
	pete := mustUserID(t, f.fixture, "pete")
	var movies int64
	if err := f.db.QueryRow(`SELECT id FROM libraries WHERE name = 'Movies'`).Scan(&movies); err != nil {
		t.Fatal(err)
	}
	scope := map[string]any{"name": "Den", "library_ids": []int64{movies}, "allow_transcode": true}
	for who, c := range map[string]struct{ tok, refusal string }{
		"a friend":          {f.friendTok, "not_household"},
		"an invited device": {f.invite(scope).token, "accounts_only"},
		"a linked server":   {f.linkServer(scope).token, "accounts_only"},
	} {
		if o := f.picksOptions(c.tok); len(o.People) != 0 || o.Sharing != nil {
			t.Errorf("%s sees %+v", who, o)
		}
		wantError(t, who+" includes pete", f.do("POST", "/api/v1/picks", c.tok, map[string]any{"with": []int64{pete}}), 403, "not_household")
		wantError(t, who+" shares", f.do("PUT", "/api/v1/me/shared-picks", c.tok, map[string]any{"shared": true}), 403, c.refusal)
		if a := f.askPicks(c.tok, map[string]any{"kind": "movie"}); len(a.Picks) == 0 {
			t.Errorf("%s got no picks of its own: %+v", who, a)
		}
	}
	wantError(t, "signed out", f.do("POST", "/api/v1/picks", "", map[string]any{}), 401, "unauthorized")
	wantError(t, "no such mood", f.do("POST", "/api/v1/picks", f.adminTok, map[string]any{"mood": "hungry"}), 400, "bad_request")
}

// Dismissing takes a title out of the picks, and taking it back returns it.
func TestDismissAndTakeBack(t *testing.T) {
	t.Parallel()
	f := newHouseholdFixture(t)
	path := fmt.Sprintf("/api/v1/picks/dismissed/%d", f.movieID)
	movies := map[string]any{"kind": "movie"}
	for i, method := range []string{"PUT", "PUT", "DELETE", "DELETE"} {
		if r := f.do(method, path, f.adminTok, nil); r.code != 204 {
			t.Fatalf("%s: %d %s", method, r.code, r.body)
		}
		gone := i < 2
		if got := f.askPicks(f.adminTok, movies).titles(); strings.Contains(got, "The Film") == gone {
			t.Errorf("after %s: picks %q", method, got)
		}
		if r := f.do("GET", "/api/v1/picks/dismissed", f.adminTok, nil); strings.Contains(string(r.body), "The Film") != gone {
			t.Errorf("after %s: dismissed %s", method, r.body)
		}
	}
	// An episode is not a pick, so it cannot be dismissed.
	wantError(t, "an episode", f.do("PUT", fmt.Sprintf("/api/v1/picks/dismissed/%d", f.episodeID), f.adminTok, nil), 404, "not_found")
}
