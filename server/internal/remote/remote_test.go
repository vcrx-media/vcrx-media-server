package remote

import (
	"context"
	"errors"
	"fmt"
	"sync"
	"testing"
	"time"
)

type clock struct {
	mu sync.Mutex
	t  time.Time
}

func (c *clock) now() time.Time { c.mu.Lock(); defer c.mu.Unlock(); return c.t }
func (c *clock) add(d time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.t = c.t.Add(d)
}

func testHub() (*Hub, *clock) {
	c := &clock{t: time.UnixMilli(1_700_000_000_000)}
	return &Hub{Now: c.now}, c
}

const phone, tvA, tvB = 1, 2, 3

func connect(t *testing.T, h *Hub, session int64, playback string) *TV {
	t.Helper()
	tv, err := h.ConnectTV(session, session)
	if err != nil {
		t.Fatal(err)
	}
	report(t, h, tv, 1, playback)
	return tv
}

func report(t *testing.T, h *Hub, tv *TV, seq int64, playback string) {
	t.Helper()
	st := State{Connection: tv.Connection, Seq: seq, Can: append([]string{}, allTypes...)}
	if playback != "" {
		st.Playback = &Playback{ID: playback, State: "playing", PositionMs: 1000, DurationMs: 60_000}
	}
	if err := h.Report(tv.session, st, 7); err != nil {
		t.Fatal(err)
	}
}

func (c *clock) cmd(id, kind, playback string) Command {
	return Command{ID: "command-" + id, Type: kind, PlaybackID: playback, ExpiresAt: c.now().Add(5 * time.Second).UnixMilli()}
}

func want(t *testing.T, what string, got, want error) {
	t.Helper()
	if !errors.Is(got, want) {
		t.Errorf("%s: got %v, want %v", what, got, want)
	}
}

func TestHubRefusesOldDuplicateAndEndedCommands(t *testing.T) {
	h, c := testHub()
	want(t, "nobody there", h.Send(phone, tvA, c.cmd("a", Key, ""), false), ErrOffline)
	tv := connect(t, h, tvA, "p1")
	want(t, "control", h.Send(phone, tvA, c.cmd("a", Pause, "p1"), false), nil)
	want(t, "again", h.Send(phone, tvA, c.cmd("a", Pause, "p1"), false), ErrDuplicate)
	want(t, "another phone's ids are its own", h.Send(9, tvA, c.cmd("a", Pause, "p1"), false), nil)
	old := c.cmd("b", Pause, "p1")
	c.add(5 * time.Second)
	want(t, "expired", h.Send(phone, tvA, old, false), ErrExpired)
	far := c.cmd("c", Pause, "p1")
	far.ExpiresAt = c.now().Add(MaxCommandAge + time.Second).UnixMilli()
	want(t, "expiry too far ahead", h.Send(phone, tvA, far, false), ErrExpired)
	want(t, "another playback", h.Send(phone, tvA, c.cmd("d", Pause, "p0"), false), ErrPlaybackEnded)
	report(t, h, tv, 2, "")
	want(t, "ended playback", h.Send(phone, tvA, c.cmd("e", Pause, "p1"), false), ErrPlaybackEnded)
	// A command id is remembered for as long as the command could still be
	// accepted, and no longer.
	if n := len(h.seen[phone]); n != 0 {
		t.Errorf("%d expired command ids kept", n)
	}
}

func TestHubDeliversInOrderAndNeverReplays(t *testing.T) {
	h, c := testHub()
	tv := connect(t, h, tvA, "p1")
	for i := range 5 {
		want(t, "send", h.Send(phone, tvA, c.cmd(fmt.Sprint(i), Seek, "p1"), false), nil)
	}
	ids := map[string]bool{}
	for range 5 {
		x := <-tv.Commands()
		ids[x.ID] = true
	}
	if len(ids) != 5 {
		t.Errorf("ids seen by the TV repeat: %v", ids)
	}
	want(t, "left waiting", h.Send(phone, tvA, c.cmd("late", Pause, "p1"), false), nil)
	again := connect(t, h, tvA, "p1")
	select {
	case <-tv.Done():
	default:
		t.Error("the old connection was not ended")
	}
	select {
	case x := <-again.Commands():
		t.Errorf("a reconnected TV was given an old command: %+v", x)
	default:
	}
	if err := h.Report(tvA, State{Connection: tv.Connection, Seq: 99}, 0); !errors.Is(err, ErrNotConnected) {
		t.Errorf("a report from the old connection: %v", err)
	}
	// The old reader leaving late must not take the new connection with it.
	h.DisconnectTV(tv)
	if _, online := h.Last(tvA); !online {
		t.Error("the new connection went with the old one")
	}
}

func TestHubIgnoresOvertakenReports(t *testing.T) {
	h, _ := testHub()
	tv := connect(t, h, tvA, "p1")
	report(t, h, tv, 5, "p2")
	report(t, h, tv, 4, "p1")
	if r, _ := h.Last(tvA); r.Playback.ID != "p2" {
		t.Errorf("an overtaken report won: %s", r.Playback.ID)
	}
}

func TestHubDropsStaleTVs(t *testing.T) {
	h, c := testHub()
	tv := connect(t, h, tvA, "p1")
	c.add(StaleAfter - time.Second)
	if _, online := h.Last(tvA); !online {
		t.Fatal("offline too early")
	}
	// Any report keeps it, even one that is too old to use.
	report(t, h, tv, 1, "p1")
	c.add(StaleAfter - time.Second)
	if _, online := h.Last(tvA); !online {
		t.Fatal("offline although it reported")
	}
	c.add(time.Second)
	if _, online := h.Last(tvA); online || h.Fresh(tv) {
		t.Error("still online with no report")
	}
	want(t, "command to a stale TV", h.Send(phone, tvA, c.cmd("a", Key, ""), false), ErrOffline)
}

func TestHubNeverWaitsForASlowReader(t *testing.T) {
	h, c := testHub()
	connect(t, h, tvA, "p1") // nobody reads its commands
	tv := connect(t, h, tvB, "p1")
	slow, err := h.Watch(phone, phone)
	if err != nil {
		t.Fatal(err)
	}
	h.Follow(slow, []int64{tvB})
	var last error
	for i := range queueLen + 1 {
		last = h.Send(phone, tvA, c.cmd(fmt.Sprint(i), Key, ""), false)
	}
	want(t, "a full queue", last, ErrBusy)
	for i := range int64(100) {
		report(t, h, tv, i+2, "p1")
	}
	want(t, "the other TV", h.Send(phone, tvB, c.cmd("other", Key, ""), false), nil)
	if len(slow.wake) != 1 {
		t.Errorf("%d wakes queued, want 1", len(slow.wake))
	}
}

func TestHubLimitsStreams(t *testing.T) {
	h, _ := testHub()
	var first *Watcher
	for i := range MaxStreamsPerUser + 1 {
		w, err := h.Watch(int64(i), 1)
		if err != nil {
			t.Fatal(err)
		}
		if i == 0 {
			first = w
		}
	}
	select {
	case <-first.Done():
		h.Unwatch(first)
	default:
		t.Error("the user's oldest stream was not ended")
	}
	for i := len(h.watchers); i < MaxStreams; i++ {
		if _, err := h.Watch(int64(i), int64(i)); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := h.Watch(999, 999); !errors.Is(err, ErrTooMany) {
		t.Errorf("over the limit: %v", err)
	}
	if _, err := h.ConnectTV(999, 999); !errors.Is(err, ErrTooMany) {
		t.Errorf("a TV over the limit: %v", err)
	}
}

func TestHubLimitsCommands(t *testing.T) {
	h, c := testHub()
	tv := connect(t, h, tvA, "")
	var err error
	for i := 0; err == nil && i <= maxLiveCommands; i++ {
		if err = h.Send(phone, tvA, c.cmd(fmt.Sprint(i), Key, ""), false); err == nil {
			<-tv.Commands()
		}
	}
	want(t, "too many live commands", err, ErrTooFast)
	c.add(5 * time.Second)
	report(t, h, tv, 2, "")
	want(t, "once they expired", h.Send(phone, tvA, c.cmd("later", Key, ""), false), nil)
}

func TestHubAsk(t *testing.T) {
	h, c := testHub()
	tv := connect(t, h, tvA, "")
	open := c.cmd("open", Open, "")
	type result struct {
		a   Answer
		err error
	}
	ask := func(ctx context.Context, x Command) chan result {
		out := make(chan result, 1)
		go func() { a, err := h.Ask(ctx, phone, tvA, x); out <- result{a, err} }()
		return out
	}
	got := ask(context.Background(), open)
	x := <-tv.Commands()
	h.Answered(tvB, x.ID, Answer{OK: true}) // not the TV that was asked
	h.Answered(tvA, x.ID, Answer{OK: false})
	if r := <-got; r.err != nil || r.a.OK {
		t.Errorf("answer: %+v, want a plain no", r)
	}
	ctx, cancel := context.WithCancel(context.Background())
	open.ID += "2"
	got = ask(ctx, open)
	<-tv.Commands()
	cancel()
	if r := <-got; !errors.Is(r.err, ErrNoAnswer) {
		t.Errorf("no answer: %v", r.err)
	}
	open.ID += "3"
	got = ask(context.Background(), open)
	<-tv.Commands()
	h.Drop(tvA)
	if r := <-got; !errors.Is(r.err, ErrOffline) {
		t.Errorf("TV gone: %v", r.err)
	}
	if len(h.asked) != 0 {
		t.Errorf("%d questions kept", len(h.asked))
	}
}

func TestHubCloseEndsEveryStream(t *testing.T) {
	h, _ := testHub()
	tv := connect(t, h, tvA, "")
	w, _ := h.Watch(phone, phone)
	h.Close()
	<-tv.Done()
	<-w.Done()
	if _, err := h.ConnectTV(tvA, tvA); !errors.Is(err, ErrClosed) {
		t.Errorf("a TV connected to a stopping server: %v", err)
	}
}

func TestBlindLeavesPlainTransport(t *testing.T) {
	h, c := testHub()
	connect(t, h, tvA, "p1")
	want(t, "pause", h.Send(phone, tvA, c.cmd("a", Pause, "p1"), true), nil)
	for _, kind := range []string{Seek, Audio, Subtitle, Skip} {
		want(t, kind, h.Send(phone, tvA, c.cmd("x"+kind, kind, "p1"), true), ErrUnsupported)
	}
}

func TestCodesWorkOnceAndExpire(t *testing.T) {
	_, c := testHub()
	codes := &Codes{Now: c.now}
	a, err := codes.New(TVIdentity{Session: tvA, UserID: 1})
	if err != nil {
		t.Fatal(err)
	}
	b, _ := codes.New(TVIdentity{Session: tvB, UserID: 2})
	if tv, err := codes.Use(" " + a[:4] + "-" + a[4:] + " "); err != nil || tv.Session != tvA {
		t.Errorf("typed with a dash: %+v %v", tv, err)
	}
	_, err = codes.Use(a)
	want(t, "used", err, ErrBadCode)
	_, err = codes.Use("")
	want(t, "empty", err, ErrBadCode)
	b2, _ := codes.New(TVIdentity{Session: tvB, UserID: 2})
	_, err = codes.Use(b)
	want(t, "replaced", err, ErrBadCode)
	c.add(CodeTTL)
	_, err = codes.Use(b2)
	want(t, "expired", err, ErrBadCode)
	b3, _ := codes.New(TVIdentity{Session: tvB, UserID: 2})
	codes.Drop(tvB)
	_, err = codes.Use(b3)
	want(t, "dropped", err, ErrBadCode)
}

func TestCommandValidate(t *testing.T) {
	pos, neg, lvl, empty, id := int64(5), int64(-5), 101, "", "t1"
	ok := func(c Command) Command { c.ID, c.ExpiresAt = "12345678", 1; return c }
	for name, c := range map[string]Command{
		"no id":             {Type: Key, Key: "up", ExpiresAt: 1},
		"no expiry":         {ID: "12345678", Type: Key, Key: "up"},
		"unknown":           ok(Command{Type: "reboot"}),
		"no playback":       ok(Command{Type: Pause}),
		"seek nowhere":      ok(Command{Type: Seek, PlaybackID: "p"}),
		"seek before start": ok(Command{Type: Seek, PlaybackID: "p", PositionMs: &neg}),
		"no audio track":    ok(Command{Type: Audio, PlaybackID: "p", TrackID: &empty}),
		"unknown key":       ok(Command{Type: Key, Key: "power"}),
		"no text":           ok(Command{Type: Text}),
		"loud":              ok(Command{Type: Volume, Level: &lvl}),
		"open nothing":      ok(Command{Type: Open}),
	} {
		if c.Validate() == nil {
			t.Errorf("%s was accepted", name)
		}
	}
	for name, c := range map[string]Command{
		"key":           ok(Command{Type: Key, Key: "up"}),
		"seek":          ok(Command{Type: Seek, PlaybackID: "p", PositionMs: &pos}),
		"subtitles off": ok(Command{Type: Subtitle, PlaybackID: "p", TrackID: &empty}),
		"audio":         ok(Command{Type: Audio, PlaybackID: "p", TrackID: &id}),
	} {
		if err := c.Validate(); err != nil {
			t.Errorf("%s: %v", name, err)
		}
	}
}

func TestReportPositionAt(t *testing.T) {
	at := time.UnixMilli(1000)
	r := Report{At: at, State: State{Playback: &Playback{State: "playing", PositionMs: 5000, DurationMs: 9000}}}
	if p := r.PositionAt(at.Add(2 * time.Second)); p != 7000 {
		t.Errorf("playing: %d", p)
	}
	if p := r.PositionAt(at.Add(time.Minute)); p != 9000 {
		t.Errorf("past the end: %d", p)
	}
	r.Playback.State = "paused"
	if p := r.PositionAt(at.Add(2 * time.Second)); p != 5000 {
		t.Errorf("paused: %d", p)
	}
}
