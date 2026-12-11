package api

import (
	"bytes"
	"encoding/json"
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
