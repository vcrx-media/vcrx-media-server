package api

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
)

// signInConcurrently sends n sign-ins for username with password at once
// from one address and counts the answers by status.
func signInConcurrently(t *testing.T, f *fixture, n int, username, password string) map[int]int {
	t.Helper()
	srv := httptest.NewServer(f.h)
	defer srv.Close()
	body, _ := json.Marshal(map[string]any{"username": username, "password": password,
		"device": map[string]any{"id": "d", "name": "n", "platform": "p", "client": "c", "client_version": "1"}})
	var mu sync.Mutex
	codes := map[int]int{}
	var wg sync.WaitGroup
	start := make(chan struct{})
	for range n {
		wg.Add(1)
		go func() {
			defer wg.Done()
			<-start
			resp, err := http.Post(srv.URL+"/api/v1/auth/login", "application/json", bytes.NewReader(body))
			if err != nil {
				t.Error(err)
				return
			}
			_ = resp.Body.Close()
			mu.Lock()
			codes[resp.StatusCode]++
			mu.Unlock()
		}()
	}
	close(start)
	wg.Wait()
	return codes
}

// The sign-in limit is 10 failures per address per window (the fixture's
// limiter). Wrong passwords sent at once must not all pass the check while
// their hashes run: each is counted before its hash, in one step with the
// check, as profile PINs are.
func TestConcurrentWrongPasswordsStopAtTheLimit(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	codes := signInConcurrently(t, f, 50, "friend", "wrong-password")
	if codes[http.StatusUnauthorized] != 10 || codes[http.StatusTooManyRequests] != 40 {
		t.Errorf("50 wrong passwords at once: %v; want 10 checked (401) and 40 refused (429)", codes)
	}
}

// A right password is not a failure: counted while its hash runs, then
// given back, so right passwords never use up the allowance. (At most the
// limit, 10, can be checked at once from one address.)
func TestConcurrentRightPasswordsAreNotCounted(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	for round := range 4 {
		if codes := signInConcurrently(t, f, 5, "friend", "friendpass1"); codes[http.StatusOK] != 5 {
			t.Fatalf("round %d, 5 right passwords at once: %v; want 5 signed in", round, codes)
		}
	}
	if codes := signInConcurrently(t, f, 10, "friend", "wrong-password"); codes[http.StatusUnauthorized] != 10 {
		t.Errorf("10 wrong passwords after 20 right ones: %v; want all 10 checked, none refused", codes)
	}
}

// Profile switches with a password count against the same buckets as sign-in,
// before the hash: wrong passwords for many profiles at once stop at the limit
// too. (Switches to one profile also run one at a time; this is the case
// that rule does not cover.)
func TestConcurrentWrongSwitchPasswordsStopAtTheLimit(t *testing.T) {
	t.Parallel()
	f := newHouseholdFixture(t)
	ctx := context.Background()
	var targets []int64
	for i := range 12 {
		u, err := f.srv.Auth.CreateUser(ctx, fmt.Sprintf("grown%02d", i), "rightpass1", "", true)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := f.db.Exec(`UPDATE users SET household = 1 WHERE id = ?`, u.ID); err != nil {
			t.Fatal(err)
		}
		targets = append(targets, u.ID)
	}
	kid := tokenOf(t, f.switchTo(f.adminTok, f.robin, nil))
	srv := httptest.NewServer(f.h)
	defer srv.Close()
	var mu sync.Mutex
	codes := map[int]int{}
	var wg sync.WaitGroup
	start := make(chan struct{})
	for _, id := range targets {
		wg.Add(1)
		go func() {
			defer wg.Done()
			body, _ := json.Marshal(map[string]any{"user_id": id, "password": "wrong-password"})
			req, _ := http.NewRequest("POST", srv.URL+"/api/v1/auth/switch", bytes.NewReader(body))
			req.Header.Set("Authorization", "Bearer "+kid)
			<-start
			resp, err := http.DefaultClient.Do(req)
			if err != nil {
				t.Error(err)
				return
			}
			_ = resp.Body.Close()
			mu.Lock()
			codes[resp.StatusCode]++
			mu.Unlock()
		}()
	}
	close(start)
	wg.Wait()
	if codes[http.StatusUnauthorized] > 10 || codes[http.StatusTooManyRequests] < 2 {
		t.Errorf("wrong passwords for 12 profiles at once: %v; want at most 10 checked (401), the rest refused (429)", codes)
	}
}
