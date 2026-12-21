package household

import (
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestLimiterTakeIsAllOrNothing(t *testing.T) {
	now := time.Unix(1000, 0)
	l := NewLimiter(15 * time.Minute)
	l.l.SetClock(func() time.Time { return now })
	tight, wide := Bucket{"a", 2}, Bucket{"b", 3}
	for i := range 2 {
		a, ok, _ := l.Take(tight, wide)
		if !ok {
			t.Fatalf("take %d refused", i)
		}
		a.Failed()
	}
	_, ok, wait := l.Take(tight, wide)
	if ok || wait != 15*time.Minute {
		t.Fatalf("third take: %v %v, want refused for 15m", ok, wait)
	}
	// The refused take charged nothing: wide still has one slot.
	last, ok, _ := l.Take(wide)
	if !ok {
		t.Fatal("a refused take charged the other bucket")
	}
	if l.Allowed(wide) {
		t.Fatal("wide should be full")
	}
	// A refund gives that slot back; the window frees the rest.
	last.Refund()
	if !l.Allowed(wide) {
		t.Fatal("refund gave nothing back")
	}
	now = now.Add(15*time.Minute + time.Second)
	if _, ok, _ := l.Take(tight); !ok {
		t.Fatal("window did not expire")
	}
	l.Reset(tight)
	if _, ok, _ := l.Take(tight, tight); !ok {
		t.Fatal("reset did not clear")
	}
}

// Two buckets with one key but different limits never share a count.
func TestLimiterBucketsKeepTheirOwnLimit(t *testing.T) {
	l := NewLimiter(time.Minute)
	for range 2 {
		a, _, _ := l.Take(Bucket{"k", 2})
		a.Failed()
	}
	if l.Allowed(Bucket{"k", 2}) {
		t.Fatal("a bucket at its limit was allowed")
	}
	if !l.Allowed(Bucket{"k", 3}) {
		t.Fatal("a wider bucket under one key was charged by the tighter one")
	}
}

// #205: Refund takes back that attempt, not whichever came last. A right PIN
// that started before a wrong one and ended after it must leave the wrong
// PIN's time, so that failure keeps its full window.
func TestLimiterRefundRemovesItsOwnAttempt(t *testing.T) {
	now := time.Unix(1000, 0)
	l := NewLimiter(time.Minute)
	l.l.SetClock(func() time.Time { return now })
	b := Bucket{"k", 2}
	right, ok, _ := l.Take(b)
	if !ok {
		t.Fatal("first take refused")
	}
	now = now.Add(30 * time.Second)
	wrong, ok, _ := l.Take(b)
	if !ok {
		t.Fatal("second take refused")
	}
	wrong.Failed()
	right.Refund()
	now = time.Unix(1000, 0).Add(time.Minute + time.Second) // past the right PIN's window, inside the wrong one's
	if !l.Allowed(b) {
		t.Fatal("one failure filled a bucket of two")
	}
	third, _, _ := l.Take(b)
	third.Failed()
	// Full again: free when the wrong PIN's failure (at 1030) expires.
	_, ok, wait := l.Take(b)
	if want := 29 * time.Second; ok || wait != want {
		t.Errorf("take = %v, wait %v; want refused for %v (the failure kept its own time)", ok, wait, want)
	}
}

// #205: Reset (the right PIN from away) clears failures already counted,
// never a guess still being hashed: if that guess is wrong, it counts.
func TestLimiterResetKeepsAttemptsStillRunning(t *testing.T) {
	l := NewLimiter(time.Minute)
	b := Bucket{"k", 1}
	running, ok, _ := l.Take(b)
	if !ok {
		t.Fatal("take refused")
	}
	l.Reset(b)
	running.Failed()
	if l.Allowed(b) {
		t.Error("a wrong PIN that was running during a reset was forgotten")
	}
	l.Reset(b)
	if !l.Allowed(b) {
		t.Error("reset did not clear a finished failure")
	}
}

// Many takes at once never charge more than the limit.
func TestLimiterTakeIsAtomic(t *testing.T) {
	l := NewLimiter(time.Minute)
	b := Bucket{"k", PINAddressLimit}
	var granted atomic.Int64
	var wg sync.WaitGroup
	for range 500 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if _, ok, _ := l.Take(b); ok {
				granted.Add(1)
			}
		}()
	}
	wg.Wait()
	if granted.Load() != PINAddressLimit {
		t.Fatalf("granted %d, want %d", granted.Load(), PINAddressLimit)
	}
}
