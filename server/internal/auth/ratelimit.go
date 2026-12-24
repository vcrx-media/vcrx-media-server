package auth

import (
	"net/netip"
	"strings"
	"sync"
	"time"
)

// Limiter counts failed logins per key (an IP, or a username) in a sliding window
// and locks the key out once it reaches the limit. LAN account keys
// (LANUserKey) get LANAccountFactor times the limit: they exist to stop a
// device on the LAN rotating addresses, not to trip over a mistyped password.
type Limiter struct {
	mu      sync.Mutex
	entries map[string][]entry
	limit   int
	window  time.Duration
	now     func() time.Time
	nextID  uint64
	limitOf func(key string) int // nil: limit, with LAN account keys widened
}

// entry is one failure, or one attempt Take counted that has not ended yet
// (pending). Reset clears failures only, never an attempt still running.
type entry struct {
	at      time.Time
	id      uint64 // 0 for a failure recorded by Fail
	pending bool
}

func NewLimiter(limit int, window time.Duration) *Limiter {
	return &Limiter{entries: map[string][]entry{}, limit: limit, window: window, now: time.Now}
}

// NewLimiterFunc is a Limiter whose limit limitOf gives per key, for callers
// whose keys do not share one limit (profile PINs).
func NewLimiterFunc(window time.Duration, limitOf func(key string) int) *Limiter {
	return &Limiter{entries: map[string][]entry{}, window: window, now: time.Now, limitOf: limitOf}
}

// SetClock replaces the limiter's clock, for tests in other packages.
func (l *Limiter) SetClock(now func() time.Time) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.now = now
}

// Allowed reports whether key may try again, and if not, how long until it may.
func (l *Limiter) Allowed(key string) (bool, time.Duration) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if wait := l.waitLocked(key); wait > 0 {
		return false, wait
	}
	return true, 0
}

// waitLocked is how long until key is under its limit again, 0 if it is.
func (l *Limiter) waitLocked(key string) time.Duration {
	recent, limit := l.prune(key), l.limitFor(key)
	if len(recent) < limit {
		return 0
	}
	// Under the limit again once all but limit-1 of them have expired.
	return max(recent[len(recent)-limit].at.Add(l.window).Sub(l.now()), time.Nanosecond)
}

// LANAccountFactor sets the LAN account limit: 10 failures per address, 50
// per account, per window with the server's defaults.
const LANAccountFactor = 5

func (l *Limiter) limitFor(key string) int {
	if l.limitOf != nil {
		return l.limitOf(key)
	}
	if strings.HasPrefix(key, lanUserPrefix) {
		return l.limit * LANAccountFactor
	}
	return l.limit
}

// Attempt is one attempt Take counted against its keys before the work (a
// password hash) that decides it. End it with Failed or Refund.
type Attempt struct {
	l    *Limiter
	id   uint64
	keys []string
}

// Take counts an attempt against every key in one step with the check: if
// any key is at its limit nothing is counted and it reports how long until
// all may try again. Counting before the work means attempts made at once
// cannot all pass the check while each is checked.
func (l *Limiter) Take(keys ...string) (*Attempt, bool, time.Duration) {
	l.mu.Lock()
	defer l.mu.Unlock()
	var wait time.Duration
	for _, key := range keys {
		wait = max(wait, l.waitLocked(key))
	}
	if wait > 0 {
		return nil, false, wait
	}
	l.nextID++
	e := entry{at: l.now(), id: l.nextID, pending: true}
	for _, key := range keys {
		l.entries[key] = append(l.entries[key], e)
	}
	return &Attempt{l: l, id: e.id, keys: keys}, true, 0
}

// Failed keeps the attempt as a failure.
func (a *Attempt) Failed() { a.end(false) }

// Refund takes the attempt back: it was not a failure.
func (a *Attempt) Refund() { a.end(true) }

func (a *Attempt) end(remove bool) {
	a.l.mu.Lock()
	defer a.l.mu.Unlock()
	for _, key := range a.keys {
		list := a.l.entries[key]
		for i := range list {
			if list[i].id != a.id {
				continue
			}
			if remove {
				a.l.entries[key] = append(list[:i:i], list[i+1:]...)
			} else {
				list[i].pending = false
			}
			break
		}
		a.l.prune(key)
	}
}

func (l *Limiter) Fail(key string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.entries[key] = append(l.prune(key), entry{at: l.now()})
}

// Reset clears key's failures. Attempts still running stay counted, and
// count as failures if they fail.
func (l *Limiter) Reset(key string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	kept := l.entries[key][:0]
	for _, e := range l.entries[key] {
		if e.pending {
			kept = append(kept, e)
		}
	}
	l.entries[key] = kept
	l.prune(key)
}

func (l *Limiter) prune(key string) []entry {
	cutoff := l.now().Add(-l.window)
	es := l.entries[key]
	i := 0
	for i < len(es) && !es[i].at.After(cutoff) {
		i++
	}
	es = es[i:]
	if len(es) == 0 {
		delete(l.entries, key)
		return nil
	}
	l.entries[key] = es
	return es
}

// UserKey normalizes a username into a limiter key, case-insensitively like the
// users table.
func UserKey(username string) string { return "user:" + strings.ToLower(username) }

const lanUserPrefix = "lanuser:"

// LANUserKey is the account's bucket for sign-ins from the LAN, kept apart from
// UserKey so failures from the internet can never lock the account at home.
func LANUserKey(username string) string { return lanUserPrefix + strings.ToLower(username) }

// Tailscale hands out addresses from these: 100.64.0.0/10 is shared address
// space (not private, so never LAN) and fd7a:115c:a1e0::/48 is a unique local
// range that IsLAN-style checks would otherwise treat as the home network.
var tailscale = []netip.Prefix{netip.MustParsePrefix("100.64.0.0/10"), netip.MustParsePrefix("fd7a:115c:a1e0::/48")}

// IsTailscale reports whether ip is a Tailscale address.
func IsTailscale(ip string) bool {
	a, err := netip.ParseAddr(ip)
	if err != nil {
		return false
	}
	a = a.Unmap()
	for _, p := range tailscale {
		if p.Contains(a) {
			return true
		}
	}
	return false
}

// IPKey is the limiter key for a client address. IPv6 clients are keyed by
// their /64, the block one home or one host is handed: a client rotating
// through privacy addresses in it still counts as one. Tailscale IPv6 is the
// exception: every peer in a tailnet shares one /64-like range, and each
// address is a different device, so one bad peer must not lock out the rest.
func IPKey(ip string) string {
	a, err := netip.ParseAddr(ip)
	if err != nil {
		return "ip:" + ip
	}
	if a = a.Unmap(); a.Is6() && !IsTailscale(a.String()) {
		if p, err := a.Prefix(64); err == nil {
			return "ip:" + p.String()
		}
	}
	return "ip:" + a.String()
}
