package api

import (
	"encoding/json"
	"fmt"
	"strings"
	"testing"
)

// The watchlist, the rating and a list each show on the title's page and on
// Home, for the person who made them and nobody else.
func TestMyTitles(t *testing.T) {
	t.Parallel()
	f := newHouseholdFixture(t)
	page := func(tok string) (on bool, rating int) {
		t.Helper()
		var d struct {
			Watchlisted bool `json:"watchlisted"`
			UserRating  int  `json:"user_rating"`
		}
		if err := json.Unmarshal(f.do("GET", fmt.Sprintf("/api/v1/items/%d", f.movieID), tok, nil).body, &d); err != nil {
			t.Fatal(err)
		}
		return d.Watchlisted, d.UserRating
	}
	onHome := func(tok, row string) bool {
		t.Helper()
		var h struct {
			Rows []struct {
				ID    string `json:"id"`
				Items []struct {
					Title string `json:"title"`
				} `json:"items"`
			} `json:"rows"`
		}
		if err := json.Unmarshal(f.do("GET", "/api/v1/home", tok, nil).body, &h); err != nil {
			t.Fatal(err)
		}
		for _, r := range h.Rows {
			if r.ID == row {
				return len(r.Items) == 1 && r.Items[0].Title == "The Film"
			}
		}
		return false
	}
	ok := func(method, path string, body any) {
		t.Helper()
		if r := f.do(method, path, f.adminTok, body); r.code != 204 {
			t.Fatalf("%s %s: %d %s", method, path, r.code, r.body)
		}
	}
	watch := fmt.Sprintf("/api/v1/watchlist/%d", f.movieID)
	rate := fmt.Sprintf("/api/v1/items/%d/rating", f.movieID)

	// Each twice: a second press changes nothing and is no error.
	for range 2 {
		ok("PUT", watch, nil)
	}
	ok("PUT", rate, map[string]any{"rating": 6})
	ok("PUT", rate, map[string]any{"rating": 8})
	if on, rating := page(f.adminTok); !on || rating != 8 {
		t.Errorf("the page says on the watchlist %v, rating %d", on, rating)
	}
	if on, rating := page(f.friendTok); on || rating != 0 {
		t.Errorf("another person's page says on the watchlist %v, rating %d", on, rating)
	}
	if !onHome(f.adminTok, "watchlist") || onHome(f.friendTok, "watchlist") {
		t.Error("the watchlist row is not its owner's alone")
	}
	for range 2 {
		ok("DELETE", watch, nil)
		ok("DELETE", rate, nil)
	}
	if on, rating := page(f.adminTok); on || rating != 0 {
		t.Errorf("taken back, the page says %v, %d", on, rating)
	}
	if onHome(f.adminTok, "watchlist") {
		t.Error("an empty watchlist is still on Home")
	}
	for _, bad := range []any{map[string]any{"rating": 0}, map[string]any{"rating": 11}, map[string]any{}} {
		wantError(t, "a rating out of range", f.do("PUT", rate, f.adminTok, bad), 400, "bad_request")
	}
	// An episode is rated on its own; a watchlist holds its show instead.
	episode := fmt.Sprintf("/api/v1/items/%d", f.episodeID)
	ok("PUT", episode+"/rating", map[string]any{"rating": 10})
	if r := f.do("GET", episode, f.adminTok, nil); !strings.Contains(string(r.body), `"user_rating":10`) {
		t.Errorf("the episode's page does not say its rating: %s", r.body)
	}
	wantError(t, "an episode", f.do("PUT", fmt.Sprintf("/api/v1/watchlist/%d", f.episodeID), f.adminTok, nil), 404, "not_found")
}

func TestUserLists(t *testing.T) {
	t.Parallel()
	f := newHouseholdFixture(t)
	type list struct {
		ID        int64  `json:"id"`
		Name      string `json:"name"`
		ItemCount int    `json:"item_count"`
		HasItem   bool   `json:"has_item"`
	}
	lists := func(tok string) []list {
		t.Helper()
		var out struct {
			Lists []list `json:"lists"`
		}
		if err := json.Unmarshal(f.do("GET", fmt.Sprintf("/api/v1/lists?item_id=%d", f.movieID), tok, nil).body, &out); err != nil {
			t.Fatal(err)
		}
		return out.Lists
	}
	made := f.do("POST", "/api/v1/lists", f.adminTok, map[string]any{"name": "  Friday   night ", "item_id": f.movieID})
	var l list
	if err := json.Unmarshal(made.body, &l); err != nil || made.code != 201 || l.Name != "Friday night" || !l.HasItem {
		t.Fatalf("made %d %s, %v", made.code, made.body, err)
	}
	wantError(t, "the same name", f.do("POST", "/api/v1/lists", f.adminTok, map[string]any{"name": "friday NIGHT"}), 409, "list_exists")
	wantError(t, "no name", f.do("POST", "/api/v1/lists", f.adminTok, map[string]any{"name": "  "}), 400, "bad_request")
	wantError(t, "a long name", f.do("POST", "/api/v1/lists", f.adminTok, map[string]any{"name": strings.Repeat("x", 61)}), 400, "bad_request")
	// The name is taken per person, and nobody else sees or reaches the list.
	if r := f.do("POST", "/api/v1/lists", f.friendTok, map[string]any{"name": "Friday night"}); r.code != 201 {
		t.Errorf("another person's list of the same name: %d %s", r.code, r.body)
	}
	path := fmt.Sprintf("/api/v1/lists/%d", l.ID)
	item := fmt.Sprintf("%s/items/%d", path, f.movieID)
	for _, call := range [][2]string{{"GET", path}, {"DELETE", path}, {"PUT", item}, {"DELETE", item}, {"GET", fmt.Sprintf("/api/v1/rows/list:%d", l.ID)}} {
		wantError(t, "another person's "+call[0], f.do(call[0], call[1], f.friendTok, nil), 404, "not_found")
	}
	if got := lists(f.adminTok); len(got) != 1 || got[0].ItemCount != 1 || !got[0].HasItem {
		t.Errorf("lists = %+v", got)
	}
	if home := string(f.do("GET", "/api/v1/home", f.adminTok, nil).body); !strings.Contains(home, fmt.Sprintf(`"id":"list:%d"`, l.ID)) {
		t.Error("the list is not on Home")
	}
	for i, method := range []string{"DELETE", "DELETE", "PUT", "PUT"} {
		if r := f.do(method, item, f.adminTok, nil); r.code != 204 {
			t.Fatalf("%s: %d %s", method, r.code, r.body)
		}
		if got := lists(f.adminTok)[0]; got.HasItem != (i >= 2) {
			t.Errorf("after %s %d: %+v", method, i, got)
		}
	}
	if _, err := f.db.Exec(`WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM n WHERE x < 49)
		INSERT INTO user_lists (user_id, name, created_at) SELECT (SELECT user_id FROM user_lists WHERE id = ?), 'l' || x, 1 FROM n`, l.ID); err != nil {
		t.Fatal(err)
	}
	wantError(t, "one list too many", f.do("POST", "/api/v1/lists", f.adminTok, map[string]any{"name": "More"}), 409, "list_full")
	if r := f.do("DELETE", path, f.adminTok, nil); r.code != 204 {
		t.Errorf("delete: %d %s", r.code, r.body)
	}
	wantError(t, "deleted", f.do("GET", path, f.adminTok, nil), 404, "not_found")

	// The newest list's id is not given again once it is deleted.
	last := int64(0)
	for range 2 {
		r := f.do("POST", "/api/v1/lists", f.friendTok, map[string]any{"name": "Short-lived"})
		if err := json.Unmarshal(r.body, &l); err != nil || r.code != 201 || l.ID == last {
			t.Fatalf("list %d after %d: %d %v", l.ID, last, r.code, err)
		}
		last = l.ID
		f.do("DELETE", fmt.Sprintf("/api/v1/lists/%d", l.ID), f.friendTok, nil)
	}
}
