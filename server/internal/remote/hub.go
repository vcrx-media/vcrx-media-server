package remote

import (
	"cmp"
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"slices"
	"strconv"
	"sync"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
)

const (
	// ReportEvery is how often a TV must report, changed or not.
	ReportEvery = 15 * time.Second
	// StaleAfter without a report, a TV is offline, whatever its connection
	// says: a TV whose plug was pulled never closes it.
	StaleAfter = 40 * time.Second
	// PingEvery is how often an idle stream carries something. It is also how
	// often a stream's own sign-in is checked again.
	PingEvery = 10 * time.Second

	MaxStreams        = 200
	MaxStreamsPerUser = 10
	// queueLen is how many commands may wait for one TV's connection.
	queueLen = 32
	// maxLiveCommands is how many unexpired commands one controller may have
	// sent, about 20 a second.
	maxLiveCommands = 600
)

var (
	ErrOffline       = errors.New("the TV is not connected")
	ErrBusy          = errors.New("the TV is not keeping up")
	ErrExpired       = errors.New("the command is too old")
	ErrDuplicate     = errors.New("the command was already sent")
	ErrPlaybackEnded = errors.New("that playback has ended")
	ErrUnsupported   = errors.New("the TV cannot do that now")
	ErrTooFast       = errors.New("too many commands")
	ErrTooMany       = errors.New("too many open remote control connections")
	ErrNotConnected  = errors.New("open the event stream first")
	ErrNoAnswer      = errors.New("the TV did not answer")
	ErrClosed        = errors.New("the server is stopping")
)

// Hub is the live half of remote control. Every method returns at once except
// Ask; nothing here ever waits for a reader, so a slow phone or TV holds up
// nobody else.
type Hub struct {
	Now func() time.Time
	// Ping is how often an idle stream is written to; 0 means PingEvery.
	Ping time.Duration
	// SlowAfter is how long one event may take to leave before its reader is cut
	// off, to connect again; 0 means ten seconds.
	SlowAfter time.Duration

	mu       sync.Mutex
	closed   bool
	next     uint64
	tvs      map[auth.SessionKey]*TV // by sign-in
	watchers map[*Watcher]bool
	seen     map[auth.SessionKey]map[string]int64 // controller sign-in: command id: expiry
	asked    map[string]question                  // by the server's command id
}

type question struct {
	tv     auth.SessionKey
	answer chan Answer
}

// Answer is how a TV says an open went. It carries no reason in the TV's own
// words: they could name a title the controller may not know about.
type Answer struct{ OK bool }

// stream is what a TV's and a controller's connection have in common.
type stream struct {
	session auth.SessionKey
	user    int64
	order   uint64
	done    chan struct{}
	ended   bool
}

// Done is closed when the hub ends the stream: replaced, signed out, over the
// limit or the server stopping.
func (s *stream) Done() <-chan struct{} { return s.done }

// end closes the stream. The hub's lock is held.
func (s *stream) end() {
	if !s.ended {
		s.ended = true
		close(s.done)
	}
}

// TV is one TV's open connection.
type TV struct {
	stream
	Connection string
	commands   chan Command
	wake       chan struct{}
	report     Report
	reported   bool
	heard      time.Time
}

// Commands are to be written to the TV in the order they arrive.
func (t *TV) Commands() <-chan Command { return t.commands }

// Changed ticks when the TV's list of paired controllers may have changed.
func (t *TV) Changed() <-chan struct{} { return t.wake }

// Watcher is one controller's open connection. Changes are not queued: Changed
// ticks and the reader looks again, so a slow one skips straight to the latest.
type Watcher struct {
	stream
	wake    chan struct{}
	follows map[auth.SessionKey]bool
}

func (w *Watcher) Changed() <-chan struct{} { return w.wake }

func poke(c chan struct{}) {
	select {
	case c <- struct{}{}:
	default:
	}
}

// Ticker ticks when an idle stream is due a ping.
func (h *Hub) Ticker() *time.Ticker {
	if h.Ping > 0 {
		return time.NewTicker(h.Ping)
	}
	return time.NewTicker(PingEvery)
}

// WriteDeadline is when an event sent now must have left.
func (h *Hub) WriteDeadline() time.Time {
	return time.Now().Add(cmp.Or(h.SlowAfter, 10*time.Second))
}

func (h *Hub) now() time.Time {
	if h.Now != nil {
		return h.Now()
	}
	return time.Now()
}

// admit makes room for one more stream of user among same, ending that user's
// oldest when they are at the limit: it is the one most likely to be a dead
// connection nobody has noticed. The lock is held.
func (h *Hub) admit(user int64, same []*stream) error {
	if h.closed {
		return ErrClosed
	}
	if len(h.tvs)+len(h.watchers) >= MaxStreams {
		return ErrTooMany
	}
	var mine []*stream
	for _, s := range same {
		if s.user == user {
			mine = append(mine, s)
		}
	}
	if len(mine) >= MaxStreamsPerUser {
		slices.SortFunc(mine, func(a, b *stream) int { return int(a.order) - int(b.order) }) //nolint:gosec // a count of connections
		mine[0].end()
	}
	return nil
}

func (h *Hub) newStream(session auth.SessionKey, user int64) stream {
	h.next++
	return stream{session: session, user: user, order: h.next, done: make(chan struct{})}
}

// ConnectTV registers a TV's stream. A second one for the same sign-in takes
// over, and commands waiting for the first are dropped, never replayed.
func (h *Hub) ConnectTV(session auth.SessionKey, user int64) (*TV, error) {
	b := make([]byte, 12)
	if _, err := rand.Read(b); err != nil {
		return nil, err
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	if old := h.tvs[session]; old != nil {
		h.removeTV(old)
	}
	same := make([]*stream, 0, len(h.tvs))
	for _, t := range h.tvs {
		if !t.ended { // or the one ended last time would be picked again
			same = append(same, &t.stream)
		}
	}
	if err := h.admit(user, same); err != nil {
		return nil, err
	}
	t := &TV{stream: h.newStream(session, user), Connection: hex.EncodeToString(b), commands: make(chan Command, queueLen),
		wake: make(chan struct{}, 1), heard: h.now()}
	if h.tvs == nil {
		h.tvs = map[auth.SessionKey]*TV{}
	}
	h.tvs[session] = t
	return t, nil
}

// removeTV ends a TV's stream and tells whoever follows it. The lock is held.
func (h *Hub) removeTV(t *TV) {
	t.end()
	if h.tvs[t.session] == t {
		delete(h.tvs, t.session)
	}
	h.wakeFollowers(t.session)
}

func (h *Hub) wakeFollowers(tv auth.SessionKey) {
	for w := range h.watchers {
		if w.follows[tv] {
			poke(w.wake)
		}
	}
}

// DisconnectTV is the TV's reader leaving.
func (h *Hub) DisconnectTV(t *TV) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.removeTV(t)
}

// Fresh reports whether the TV has reported recently enough to count.
func (h *Hub) Fresh(t *TV) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.fresh(t)
}

func (h *Hub) fresh(t *TV) bool { return !t.ended && h.now().Sub(t.heard) < StaleAfter }

// live is the connected TV of a sign-in, nil when it has none or is stale.
func (h *Hub) live(session auth.SessionKey) *TV {
	if t := h.tvs[session]; t != nil && h.fresh(t) {
		return t
	}
	return nil
}

// Report takes a TV's state. A report overtaken by a newer one is ignored.
func (h *Hub) Report(session auth.SessionKey, st State, itemID int64) error {
	h.mu.Lock()
	defer h.mu.Unlock()
	t := h.tvs[session]
	if t == nil || t.ended || t.Connection != st.Connection {
		return ErrNotConnected
	}
	t.heard = h.now()
	if t.reported && st.Seq <= t.report.Seq {
		return nil
	}
	t.report, t.reported = Report{State: st, At: h.now(), ItemID: itemID}, true
	h.wakeFollowers(session)
	return nil
}

// Last is a TV's last report and whether the TV is online. A TV that has
// connected but not reported yet is not online: nothing is known about it.
func (h *Hub) Last(session auth.SessionKey) (Report, bool) {
	h.mu.Lock()
	defer h.mu.Unlock()
	t := h.live(session)
	if t == nil || !t.reported {
		return Report{}, false
	}
	return t.report, true
}

// Watch registers a controller's stream.
func (h *Hub) Watch(session auth.SessionKey, user int64) (*Watcher, error) {
	h.mu.Lock()
	defer h.mu.Unlock()
	same := make([]*stream, 0, len(h.watchers))
	for w := range h.watchers {
		if !w.ended {
			same = append(same, &w.stream)
		}
	}
	if err := h.admit(user, same); err != nil {
		return nil, err
	}
	w := &Watcher{stream: h.newStream(session, user), wake: make(chan struct{}, 1), follows: map[auth.SessionKey]bool{}}
	if h.watchers == nil {
		h.watchers = map[*Watcher]bool{}
	}
	h.watchers[w] = true
	return w, nil
}

// Unwatch is the controller's reader leaving.
func (h *Hub) Unwatch(w *Watcher) {
	h.mu.Lock()
	defer h.mu.Unlock()
	w.end()
	delete(h.watchers, w)
}

// Follow sets which TVs' changes wake w. Call it before reading their state,
// so a change in between is not missed.
func (h *Hub) Follow(w *Watcher, tvs []auth.SessionKey) {
	h.mu.Lock()
	defer h.mu.Unlock()
	w.follows = map[auth.SessionKey]bool{}
	for _, id := range tvs {
		w.follows[id] = true
	}
}

// PairingsChanged wakes the two ends of a pairing that was made or removed.
func (h *Hub) PairingsChanged(tv, controller auth.SessionKey) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if t := h.tvs[tv]; t != nil {
		poke(t.wake)
	}
	for w := range h.watchers {
		if w.session == controller {
			poke(w.wake)
		}
	}
}

// DropTV ends a sign-in's part as a TV. What it does as a controller goes on.
func (h *Hub) DropTV(session auth.SessionKey) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.dropTV(session)
}

func (h *Hub) dropTV(session auth.SessionKey) {
	if t := h.tvs[session]; t != nil {
		h.removeTV(t)
	}
}

// Drop ends every stream of a sign-in that is over.
func (h *Hub) Drop(session auth.SessionKey) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.dropTV(session)
	for w := range h.watchers {
		if w.session == session {
			w.end()
		}
	}
	delete(h.seen, session)
}

// Close ends every stream, so a server that is stopping does not wait for them.
func (h *Hub) Close() {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.closed = true
	for _, t := range h.tvs {
		h.removeTV(t)
	}
	for w := range h.watchers {
		w.end()
	}
}

// Send queues a command for a TV. from is the controller's sign-in, whose
// command ids are its own. blindly says the controller may not know what is
// playing, which leaves it plain transport.
func (h *Hub) Send(from, tv auth.SessionKey, c Command, blindly bool) error {
	h.mu.Lock()
	defer h.mu.Unlock()
	_, err := h.send(from, tv, c, blindly, c.ExpiresAt)
	return err
}

// answerTrip is how long before the asker stops waiting a TV must give up, so
// that its answer can still arrive.
const answerTrip = time.Second

// Ask sends a command the TV answers, and waits for the answer until ctx ends.
// The TV is told to give up before that, however long the command itself is
// good for: a title must not start after the controller heard that it did not.
func (h *Hub) Ask(ctx context.Context, from, tv auth.SessionKey, c Command) (Answer, error) {
	until := c.ExpiresAt
	if d, ok := ctx.Deadline(); ok {
		until = min(until, d.Add(-answerTrip).UnixMilli())
	}
	h.mu.Lock()
	id, err := h.send(from, tv, c, false, until)
	if err != nil {
		h.mu.Unlock()
		return Answer{}, err
	}
	q := question{tv: tv, answer: make(chan Answer, 1)}
	if h.asked == nil {
		h.asked = map[string]question{}
	}
	h.asked[id] = q
	gone := h.tvs[tv].done
	h.mu.Unlock()
	defer func() {
		h.mu.Lock()
		delete(h.asked, id)
		h.mu.Unlock()
	}()
	select {
	case a := <-q.answer:
		return a, nil
	case <-gone:
		return Answer{}, ErrOffline
	case <-ctx.Done():
		return Answer{}, ErrNoAnswer
	}
}

// send does the work of Send and returns the id the TV sees. The lock is held,
// so what one controller sends in order is queued in order. until is the expiry
// the TV gets; the id is remembered for the command's own.
func (h *Hub) send(from, tv auth.SessionKey, c Command, blindly bool, until int64) (string, error) {
	now := h.now()
	if now.UnixMilli() >= c.ExpiresAt {
		return "", ErrExpired
	}
	if c.ExpiresAt > now.Add(MaxCommandAge).UnixMilli() {
		return "", ErrExpired
	}
	mine := h.seen[from]
	for id, exp := range mine {
		// An expired id cannot come back: its command would be too old.
		if now.UnixMilli() >= exp {
			delete(mine, id)
		}
	}
	if _, dup := mine[c.ID]; dup {
		return "", ErrDuplicate
	}
	if len(mine) >= maxLiveCommands {
		return "", ErrTooFast
	}
	t := h.live(tv)
	if t == nil || !t.reported {
		return "", ErrOffline
	}
	if OnPlayback(c.Type) && (t.report.Playback == nil || t.report.Playback.ID != c.PlaybackID) {
		return "", ErrPlaybackEnded
	}
	can := t.report.Can
	if blindly {
		can = Blind(can)
	}
	if !slices.Contains(can, c.Type) {
		return "", ErrUnsupported
	}
	client, expires := c.ID, c.ExpiresAt
	c = c.only()
	c.ExpiresAt = until
	h.next++
	// Unique for good, a server restart included.
	c.ID = t.Connection[:12] + "-" + strconv.FormatUint(h.next, 10)
	select {
	case t.commands <- c:
	default:
		return "", ErrBusy
	}
	if h.seen == nil {
		h.seen = map[auth.SessionKey]map[string]int64{}
	}
	if h.seen[from] == nil {
		h.forgetExpired(now.UnixMilli())
		h.seen[from] = map[string]int64{}
	}
	h.seen[from][client] = expires
	return c.ID, nil
}

// forgetExpired drops the ids of controllers that have nothing live left. A
// sign-in can end without a word to the hub (a changed password, say), and its
// ids would otherwise stay for good. The lock is held.
func (h *Hub) forgetExpired(now int64) {
	for who, ids := range h.seen {
		live := false
		for _, exp := range ids {
			live = live || now < exp
		}
		if !live {
			delete(h.seen, who)
		}
	}
}

// Due reports whether a command taken from t's queue may still be written to
// it: not when it waited too long, nor once t's connection has ended, since a
// reader can find both a command and Done waiting.
func (h *Hub) Due(t *TV, c Command) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	return !t.ended && h.now().UnixMilli() < c.ExpiresAt
}

// Answered is a TV's answer to a command it was asked. One nobody waits for
// any more, or another TV's, is ignored.
func (h *Hub) Answered(tv auth.SessionKey, id string, a Answer) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if q, ok := h.asked[id]; ok && q.tv == tv {
		delete(h.asked, id)
		q.answer <- a
	}
}
