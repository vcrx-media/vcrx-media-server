package auth

import (
	"testing"
	"time"
)

func clockAt(l *Limiter, t *time.Time) { l.now = func() time.Time { return *t } }

// Take counts against every key or none: one key at its limit refuses the
// attempt and charges nothing to the others.
func TestTakeIsAllOrNothing(t *testing.T) {
	l := NewLimiter(1, time.Minute)
	now := time.Unix(1000, 0)
	clockAt(l, &now)
	l.Fail("full")
	if _, ok, wait := l.Take("free", "full"); ok || wait <= 0 {
		t.Fatalf("taken with one key full: ok=%v wait=%v", ok, wait)
	}
	if ok, _ := l.Allowed("free"); !ok {
		t.Error("a refused attempt was charged to the other key")
	}
}

// Refund takes back that attempt, not whichever came last: a success that
// started before a failure and ended after it must leave the failure's time,
// so the failure keeps its full window.
func TestRefundRemovesItsOwnAttempt(t *testing.T) {
	l := NewLimiter(1, time.Minute)
	now := time.Unix(1000, 0)
	clockAt(l, &now)
	right, ok, _ := l.Take("k")
	if !ok {
		t.Fatal("first take refused")
	}
	l.limit = 2 // room for a second attempt while the first runs
	now = now.Add(30 * time.Second)
	wrong, ok, _ := l.Take("k")
	if !ok {
		t.Fatal("second take refused")
	}
	wrong.Failed()
	right.Refund()
	l.limit = 1
	now = time.Unix(1000, 0).Add(time.Minute + time.Second) // past the first's window, inside the second's
	if ok, _ := l.Allowed("k"); ok {
		t.Error("the failure expired with the refunded attempt's time")
	}
}

// Reset (a right password from the internet) clears failures already
// counted, never an attempt still running: if that attempt fails, it counts.
func TestResetKeepsAttemptsStillRunning(t *testing.T) {
	l := NewLimiter(1, time.Minute)
	running, ok, _ := l.Take("k")
	if !ok {
		t.Fatal("take refused")
	}
	l.Reset("k")
	running.Failed()
	if ok, _ := l.Allowed("k"); ok {
		t.Error("a failure that was running during a reset was forgotten")
	}
	l.Reset("k")
	if ok, _ := l.Allowed("k"); !ok {
		t.Error("reset did not clear a finished failure")
	}
}

// The wait is until the key is under its limit again: past the limit, that
// is when all but limit-1 of its failures have expired, not the oldest.
func TestWaitIsUntilUnderTheLimit(t *testing.T) {
	l := NewLimiter(2, time.Minute)
	now := time.Unix(1000, 0)
	clockAt(l, &now)
	for i := range 3 {
		now = time.Unix(1000+int64(i)*10, 0)
		l.Fail("k")
	}
	_, wait := l.Allowed("k")
	if want := time.Unix(1010, 0).Add(time.Minute).Sub(now); wait != want {
		t.Errorf("wait = %v, want %v", wait, want)
	}
}
