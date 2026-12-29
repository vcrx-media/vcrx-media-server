package api

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/admin"
	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/household"
	"github.com/pete-builds/vcrx-media-server/server/internal/remote"
)

// remoteFixture runs the server for real, since the event streams need a
// connection that stays open.
type remoteFixture struct {
	*fixture
	hs *httptest.Server
}

func newRemoteFixture(t *testing.T) *remoteFixture {
	t.Helper()
	f := &remoteFixture{fixture: newFixture(t)}
	f.srv.PINs = household.NewLimiter(household.PINWindow)
	f.srv.RemoteHub.Ping, f.srv.RemoteHub.SlowAfter = 50*time.Millisecond, time.Hour
	f.serve()
	return f
}

// serve starts the server as main does, with a read timeout far shorter than
// its streams last.
func (f *remoteFixture) serve() {
	cfg := f.srv.HTTPServer("")
	cfg.ReadTimeout = 300 * time.Millisecond
	hs := httptest.NewUnstartedServer(nil)
	hs.Config = cfg
	hs.Start()
	f.hs = hs
	f.t.Cleanup(func() { f.srv.RemoteHub.Close(); hs.Close() })
}

// call makes a request the test does not expect to be about streams.
func (f *remoteFixture) call(method, path, tok string, body any) resp {
	return f.do(method, path, tok, body)
}

// signIn is a new device of an account.
func (f *remoteFixture) signIn(user, device string) string {
	f.t.Helper()
	tok, _, err := f.srv.Auth.SignInAs(context.Background(), user, deviceJSON{Name: device}.device(), "192.168.1.9")
	if err != nil {
		f.t.Fatal(err)
	}
	return tok
}

// sessionKey is what the hub knows a sign-in by.
func (f *fixture) sessionKey(id int64) (k auth.SessionKey) {
	f.t.Helper()
	var hash []byte
	if err := f.db.QueryRow(`SELECT token_hash FROM auth_sessions WHERE id = ?`, id).Scan(&hash); err != nil {
		f.t.Fatal(err)
	}
	copy(k[:], hash)
	return k
}

type event struct {
	name string
	data string
}

// events reads an event stream, dropping pings unless asked.
type events struct {
	t      *testing.T
	c      chan event
	cancel context.CancelFunc
}

func (f *remoteFixture) stream(path, tok string) *events {
	f.t.Helper()
	ctx, cancel := context.WithCancel(context.Background())
	req, _ := http.NewRequestWithContext(ctx, "GET", f.hs.URL+path, nil)
	req.Header.Set("Authorization", "Bearer "+tok)
	res, err := http.DefaultTransport.RoundTrip(req) //nolint:bodyclose // closed when the reader below ends
	if err != nil {
		f.t.Fatal(err)
	}
	if res.StatusCode != 200 || res.Header.Get("Content-Type") != "text/event-stream" {
		b, _ := io.ReadAll(res.Body)
		f.t.Fatalf("%s: %d %s", path, res.StatusCode, b)
	}
	e := &events{t: f.t, c: make(chan event, 100), cancel: cancel}
	f.t.Cleanup(cancel)
	go func() {
		defer close(e.c)
		defer func() { _ = res.Body.Close() }()
		var ev event
		sc := bufio.NewScanner(res.Body)
		for sc.Scan() {
			switch line := sc.Text(); {
			case strings.HasPrefix(line, "event: "):
				ev.name = line[7:]
			case strings.HasPrefix(line, "data: "):
				ev.data = line[6:]
			case line == "":
				e.c <- ev
				ev = event{}
			}
		}
	}()
	return e
}

// next waits for the next event of a kind and decodes it.
func (e *events) next(name string, v any) string {
	e.t.Helper()
	late := time.After(10 * time.Second)
	for {
		select {
		case ev, ok := <-e.c:
			if !ok {
				e.t.Fatalf("the stream ended before a %s event", name)
			}
			if ev.name != name {
				continue
			}
			if v != nil {
				if err := json.Unmarshal([]byte(ev.data), v); err != nil {
					e.t.Fatal(err)
				}
			}
			return ev.data
		case <-late:
			e.t.Fatalf("no %s event", name)
		}
	}
}

// ends waits for the server to end the stream.
func (e *events) ends(why string) {
	e.t.Helper()
	late := time.After(10 * time.Second)
	for {
		select {
		case _, ok := <-e.c:
			if !ok {
				return
			}
		case <-late:
			e.t.Fatalf("the stream is still open: %s", why)
		}
	}
}

// fakeTV is a signed-in TV that plays whatever it is told to.
type fakeTV struct {
	f    *remoteFixture
	tok  string
	ev   *events
	conn string
	seq  int64
	can  []string
}

func (f *remoteFixture) tv(user, name string) *fakeTV {
	f.t.Helper()
	tv := &fakeTV{f: f, tok: f.signIn(user, name)}
	tv.connect()
	return tv
}

func (tv *fakeTV) connect() {
	tv.f.t.Helper()
	tv.ev = tv.f.stream("/api/v1/remote/tv/events", tv.tok)
	var hello struct{ Connection string }
	tv.ev.next("hello", &hello)
	tv.conn, tv.seq = hello.Connection, 0
	if tv.can == nil {
		tv.can = everything
	}
	tv.report(nil)
}

var everything = []string{"open", "play", "pause", "stop", "seek", "seek_by", "next", "skip", "audio", "subtitle", "key", "text", "volume"}

func (tv *fakeTV) report(playback map[string]any) {
	tv.f.t.Helper()
	tv.seq++
	r := tv.f.call("PUT", tvStatePath, tv.tok, map[string]any{"connection": tv.conn, "seq": tv.seq, "can": tv.can, "playback": playback})
	if r.code != 204 {
		tv.f.t.Fatalf("report: %d %s", r.code, r.body)
	}
}

// session starts playback of an item and returns its session.
func (f *remoteFixture) session(tok string, item int64) string {
	f.t.Helper()
	r := f.call("POST", "/api/v1/playback/sessions", tok, map[string]any{"item_id": item, "capabilities": tclCaps()})
	var out struct {
		SessionID string `json:"session_id"`
	}
	r.json(f.t, &out)
	if r.code != 201 {
		f.t.Fatalf("session: %d %s", r.code, r.body)
	}
	return out.SessionID
}

// plays starts an item on the TV and reports it.
func (tv *fakeTV) plays(item int64, id string, pos int64) {
	tv.f.t.Helper()
	tv.report(map[string]any{"id": id, "session_id": tv.f.session(tv.tok, item), "state": "playing", "position_ms": pos,
		"duration_ms": 6_000_000, "skip": "intro", "audio": []map[string]any{{"id": "a1", "label": "Secret Commentary", "selected": true}}})
}

func (tv *fakeTV) code() string {
	tv.f.t.Helper()
	r := tv.f.call("POST", "/api/v1/remote/tv/code", tv.tok, nil)
	var out struct{ Code, URL string }
	r.json(tv.f.t, &out)
	if r.code != 200 || out.Code == "" {
		tv.f.t.Fatalf("code: %d %s", r.code, r.body)
	}
	return out.Code
}

// pair pairs a controller with the TV and returns the pairing.
func (tv *fakeTV) pair(controller string) int64 {
	tv.f.t.Helper()
	r := tv.f.call("POST", "/api/v1/remote/pair", controller, map[string]any{"code": tv.code()})
	if r.code != 201 {
		tv.f.t.Fatalf("pair: %d %s", r.code, r.body)
	}
	var out struct{ Device struct{ ID int64 } }
	r.json(tv.f.t, &out)
	return out.Device.ID
}

func (f *remoteFixture) command(tok string, pairing int64, c map[string]any) resp {
	return f.call("POST", fmt.Sprintf("/api/v1/remote/devices/%d/commands", pairing), tok, freshCommand(c))
}

func (f *remoteFixture) devices(tok string) string {
	f.t.Helper()
	r := f.call("GET", "/api/v1/remote/devices", tok, nil)
	if r.code != 200 {
		f.t.Fatalf("devices: %d %s", r.code, r.body)
	}
	return string(r.body)
}

func (f *remoteFixture) refused(what string, r resp, status int, code string) {
	f.t.Helper()
	if r.code != status || !strings.Contains(string(r.body), `"`+code+`"`) {
		f.t.Errorf("%s: %d %s, want %d %s", what, r.code, r.body, status, code)
	}
}

func (f *remoteFixture) switchTo(tok, user string, cred map[string]any) string {
	f.t.Helper()
	var id int64
	if err := f.db.QueryRow(`SELECT id FROM users WHERE username = ?`, user).Scan(&id); err != nil {
		f.t.Fatal(err)
	}
	body := map[string]any{"user_id": id}
	for k, v := range cred {
		body[k] = v
	}
	r := f.call("POST", "/api/v1/auth/switch", tok, body)
	var out struct{ Token string }
	r.json(f.t, &out)
	if r.code != 200 || out.Token == "" {
		f.t.Fatalf("switch to %s: %d %s", user, r.code, r.body)
	}
	return out.Token
}

func (f *remoteFixture) profile(body map[string]any) {
	f.t.Helper()
	if r := f.call("POST", "/api/v1/admin/profiles", f.adminTok, body); r.code != 201 {
		f.t.Fatalf("profile: %d %s", r.code, r.body)
	}
}

func TestRemotePairControlAndUnpair(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	tv := f.tv("pete", "Den TV")
	phone := f.signIn("pete", "Pete's phone")

	// The same account is not enough: nothing is listed or controllable.
	if d := f.devices(phone); !strings.Contains(d, `"devices":[]`) {
		t.Fatalf("an unpaired TV is listed: %s", d)
	}
	id := tv.pair(phone)
	var phones struct{ Phones []remotePhoneJSON }
	tv.ev.next("phones", &phones)
	if len(phones.Phones) != 1 || phones.Phones[0].Name != "Pete's phone" {
		t.Errorf("the TV was told %+v", phones)
	}
	watch := f.stream("/api/v1/remote/events", phone)
	tv.plays(f.movieID, "p1", 5000)
	for !strings.Contains(watch.next("devices", nil), `"title":"The Film"`) {
	}

	if r := f.command(phone, id, map[string]any{"type": "seek", "playback_id": "p1", "position_ms": 90000}); r.code != 202 {
		t.Fatalf("seek: %d %s", r.code, r.body)
	}
	var c remote.Command
	tv.ev.next("command", &c)
	if c.Type != "seek" || c.PositionMs == nil || *c.PositionMs != 90000 || c.PlaybackID != "p1" {
		t.Errorf("the TV got %+v", c)
	}
	f.refused("another playback", f.command(phone, id, map[string]any{"type": "pause", "playback_id": "p0"}), 409, "playback_ended")
	// A replay of the very same request.
	body := map[string]any{"id": "one-press-only", "expires_at": time.Now().Add(20 * time.Second).UnixMilli(), "type": "pause", "playback_id": "p1"}
	path := fmt.Sprintf("/api/v1/remote/devices/%d/commands", id)
	if r := f.call("POST", path, phone, body); r.code != 202 {
		t.Fatalf("pause: %d %s", r.code, r.body)
	}
	f.refused("a replay", f.call("POST", path, phone, body), 409, "duplicate_command")

	// Another device of the same account, and another account, know the id.
	other := f.signIn("pete", "Another phone")
	f.refused("not paired", f.command(other, id, map[string]any{"type": "key", "key": "up"}), 404, "not_paired")
	f.refused("someone else's pairing", f.call("DELETE", fmt.Sprintf("/api/v1/remote/devices/%d", id), other, nil), 404, "not_paired")
	f.refused("the phone is not the TV", f.call("DELETE", fmt.Sprintf("/api/v1/remote/tv/phones/%d", id), phone, nil), 404, "not_paired")

	// Each end, and an admin, can end it, and both ends hear of it.
	f.call("DELETE", fmt.Sprintf("/api/v1/remote/devices/%d", id), phone, nil)
	for !strings.Contains(watch.next("devices", nil), `"devices":[]`) {
	}
	for who, path := range map[string]string{phone: "/api/v1/remote/devices/%d", tv.tok: "/api/v1/remote/tv/phones/%d", f.adminTok: "/api/v1/admin/remotes/%d"} {
		id := tv.pair(phone)
		for !strings.Contains(watch.next("devices", nil), "Den TV") {
		}
		if r := f.call("DELETE", fmt.Sprintf(path, id), who, nil); r.code != 204 {
			t.Fatalf("unpair %s: %d %s", path, r.code, r.body)
		}
		for !strings.Contains(watch.next("devices", nil), `"devices":[]`) {
		}
		f.refused("after "+path, f.command(phone, id, map[string]any{"type": "key", "key": "up"}), 404, "not_paired")
	}
}

func TestRemoteCodes(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	tv := f.tv("pete", "Den TV")
	phone := f.signIn("pete", "Phone")
	pair := func(tok, code string) resp {
		return f.call("POST", "/api/v1/remote/pair", tok, map[string]any{"code": code})
	}
	code := tv.code()
	f.refused("the TV itself", pair(tv.tok, code), 400, "same_device")
	if r := pair(phone, strings.ToLower(code)); r.code != 201 {
		t.Errorf("the phone, after the TV was refused: %d %s", r.code, r.body)
	}
	f.refused("a used code", pair(phone, code), 404, "code_not_found")
	// A TV that turned remote control off takes its code back.
	code = tv.code()
	if r := f.call("DELETE", "/api/v1/remote/tv", tv.tok, nil); r.code != 204 {
		t.Fatalf("off: %d", r.code)
	}
	tv.ev.ends("remote control was turned off")
	f.refused("code of a TV that is off", pair(phone, code), 404, "code_not_found")
	// And one that signed out too.
	tv.connect()
	code = tv.code()
	f.call("POST", "/api/v1/auth/logout", tv.tok, nil)
	f.refused("code of a signed-out TV", pair(phone, code), 404, "code_not_found")

	// A refusal and three wrong codes so far; a burst of wrong ones cannot get past ten.
	var wg sync.WaitGroup
	var mu sync.Mutex
	looked := 0
	for range 30 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if r := pair(phone, "BBBB-BBBB"); r.code == 404 {
				mu.Lock()
				looked++
				mu.Unlock()
			}
		}()
	}
	wg.Wait()
	if looked != 6 {
		t.Errorf("%d more guesses were looked at, want 6", looked)
	}
}

// A refused phone leaves the code working, so its tries must run out as wrong
// codes do, and it must learn no more than that the code was one.
func TestRemoteRefusedPhoneCannotTryWithoutLimit(t *testing.T) {
	t.Parallel()
	pair := func(f *remoteFixture, tok, code string) resp {
		return f.call("POST", "/api/v1/remote/pair", tok, map[string]any{"code": code})
	}
	setup := func(t *testing.T) (f *remoteFixture, kid, code string) {
		f = newRemoteFixture(t)
		f.profile(map[string]any{"name": "Junior", "kid": true})
		return f, f.signIn("Junior", "Tablet"), f.tv("pete", "Den TV").code()
	}
	t.Run("a wrong code counts", func(t *testing.T) {
		t.Parallel()
		f, kid, code := setup(t)
		for range 10 {
			f.refused("a wrong code", pair(f, kid, "BBBB-BBBB"), 404, "code_not_found")
		}
		f.refused("the right code after ten wrong ones", pair(f, f.adminTok, code), 429, "rate_limited")
	})
	t.Run("a refusal counts", func(t *testing.T) {
		t.Parallel()
		f, kid, code := setup(t)
		for range 10 {
			f.refused("a kid with an adult's code", pair(f, kid, code), 403, "profile_not_allowed")
		}
		f.refused("an eleventh try", pair(f, kid, code), 429, "rate_limited")
		f.refused("a guess after ten refusals", pair(f, kid, "BBBB-BBBB"), 429, "rate_limited")
	})
	t.Run("a refusal says nothing about the TV", func(t *testing.T) {
		t.Parallel()
		f, kid, code := setup(t)
		r := pair(f, kid, code)
		want := `{"error":"profile_not_allowed","message":"This profile can only control a TV that is using the same profile."}`
		if got := strings.TrimSpace(string(r.body)); r.code != 403 || got != want {
			t.Errorf("a refused kid was told %d %s, want 403 %s", r.code, got, want)
		}
	})
}

// What a kid's phone, an invited device or a linked server may not do.
func TestRemoteWhoMayControlWhom(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	f.profile(map[string]any{"name": "Junior", "kid": true})
	f.profile(map[string]any{"name": "Other Kid", "kid": true})
	tv := f.tv("pete", "Den TV")
	pair := func(tok string, tv *fakeTV) resp {
		return f.call("POST", "/api/v1/remote/pair", tok, map[string]any{"code": tv.code()})
	}
	kid := f.signIn("Junior", "Tablet")
	f.refused("a kid with an adult's TV", pair(kid, tv), 403, "profile_not_allowed")
	// The refusal leaves the code on the TV's screen working, once.
	code := map[string]any{"code": tv.code()}
	f.refused("a kid with the code on screen", f.call("POST", "/api/v1/remote/pair", kid, code), 403, "profile_not_allowed")
	if r := f.call("POST", "/api/v1/remote/pair", f.adminTok, code); r.code != 201 {
		t.Errorf("an adult after a kid was refused: %d %s", r.code, r.body)
	}
	f.refused("the same code again", f.call("POST", "/api/v1/remote/pair", f.adminTok, code), 404, "code_not_found")
	f.refused("a kid with another kid's TV", pair(kid, f.tv("Other Kid", "Attic TV")), 403, "profile_not_allowed")
	kidTV := f.tv("Junior", "Play room TV")
	if r := pair(kid, kidTV); r.code != 201 {
		t.Errorf("a kid with their own TV: %d %s", r.code, r.body)
	}
	if r := pair(f.adminTok, kidTV); r.code != 201 {
		t.Errorf("a parent with a kid's TV: %d %s", r.code, r.body)
	}
	// The friend's resolution limit is not a limit on titles; a rating cap is.
	id := tv.pair(f.friendTok)
	rating := "PG"
	var friend int64
	if err := f.db.QueryRow(`SELECT id FROM users WHERE username = 'friend'`).Scan(&friend); err != nil {
		t.Fatal(err)
	}
	if err := f.srv.Admin.SetPolicy(context.Background(), friend, admin.UserPolicy{MaxContentRating: &rating, AllowTranscode: true}); err != nil {
		t.Fatal(err)
	}
	f.refused("capped after pairing", f.command(f.friendTok, id, map[string]any{"type": "key", "key": "up"}), 404, "not_paired")

	device := f.invite(map[string]any{"name": "Guest", "library_ids": []int64{f.libraryID("Movies")}, "allow_transcode": true})
	server := f.linkServer(map[string]any{"name": "Friend", "library_ids": []int64{f.libraryID("Movies")}, "allow_transcode": true})
	for _, rt := range f.srv.remoteRoutes() {
		for who, tok := range map[string]string{"invited device": device.token, "linked server": server.token} {
			if r := f.call(rt.Method, routeParam.ReplaceAllString(rt.Path, "1"), tok, nil); r.code != 403 {
				t.Errorf("%s %s: the %s got %d", rt.Method, rt.Path, who, r.code)
			}
		}
	}
}

// A TV that changes profile keeps only the phones that cover the new one.
func TestRemoteProfileSwitch(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	f.profile(map[string]any{"name": "Junior", "kid": true})
	f.profile(map[string]any{"name": "Sam"})
	f.profile(map[string]any{"name": "Robin", "pin": "4711"})
	tv := f.tv("Sam", "Den TV")
	phones := map[string]string{}
	for _, who := range []string{"pete", "Sam", "Robin"} {
		phones[who] = f.signIn(who, who+"'s phone")
		tv.pair(phones[who])
	}
	paired := func() string {
		t.Helper()
		var out []string
		for _, who := range []string{"pete", "Sam", "Robin"} {
			if !strings.Contains(f.devices(phones[who]), `"devices":[]`) {
				out = append(out, who)
			}
		}
		return strings.Join(out, " ")
	}
	old := tv.ev
	move := func(to string, cred map[string]any, want string) {
		t.Helper()
		old = tv.ev
		tv.tok = f.switchTo(tv.tok, to, cred)
		if got := paired(); got != want {
			t.Errorf("TV now %s: still paired %q, want %q", to, got, want)
		}
	}
	move("Junior", nil, "pete Sam Robin")
	old.ends("the TV left that profile")
	tv.connect()
	if d := f.devices(phones["Sam"]); !strings.Contains(d, `"online":true`) || !strings.Contains(d, `"profile":"Junior"`) {
		t.Errorf("the pairing did not follow the TV: %s", d)
	}
	// Robin has a PIN: only Robin's own phone stays.
	move("Robin", map[string]any{"pin": "4711"}, "Robin")
	// An admin's profile is never covered for anyone else.
	move("pete", map[string]any{"password": "adminpass1"}, "")

	// The other end: a phone that changes profile is a new sign-in.
	tv.connect()
	tv.pair(phones["pete"])
	kid := f.switchTo(phones["pete"], "Junior", nil)
	if d := f.devices(kid); !strings.Contains(d, `"devices":[]`) {
		t.Errorf("a phone's pairing followed it to a kid's profile: %s", d)
	}
}

// Either sign-in ending ends the pairing and both open streams.
func TestRemoteEndsWithEitherSignIn(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	pairings := func() int {
		var n int
		if err := f.db.QueryRow(`SELECT COUNT(*) FROM remote_pairings`).Scan(&n); err != nil {
			t.Fatal(err)
		}
		return n
	}
	tv := f.tv("pete", "Den TV")
	phone := f.signIn("friend", "Phone")
	tv.pair(phone)
	watch := f.stream("/api/v1/remote/events", phone)
	f.call("POST", "/api/v1/auth/logout", phone, nil)
	watch.ends("the phone signed out")
	if n := pairings(); n != 0 {
		t.Errorf("%d pairings after the phone signed out", n)
	}
	// Ways out that never pass the phone's own sign-out: found at the ping.
	for how, q := range map[string]string{
		"password changed": `DELETE FROM auth_sessions WHERE user_id = (SELECT id FROM users WHERE username = 'friend')`,
		"expired":          `UPDATE auth_sessions SET expires_at = 1 WHERE user_id = (SELECT id FROM users WHERE username = 'friend')`,
		"disabled":         `UPDATE users SET disabled = 1 WHERE username = 'friend'`,
	} {
		phone = f.signIn("friend", "Phone")
		id := tv.pair(phone)
		watch = f.stream("/api/v1/remote/events", phone)
		if _, err := f.db.Exec(q); err != nil {
			t.Fatal(err)
		}
		watch.ends(how)
		if r := f.command(phone, id, map[string]any{"type": "key", "key": "up"}); r.code != 401 {
			t.Errorf("%s: command answered %d", how, r.code)
		}
		if _, err := f.db.Exec(`UPDATE users SET disabled = 0`); err != nil {
			t.Fatal(err)
		}
	}
	// The TV's side.
	id := tv.pair(f.adminTok)
	if _, err := f.db.Exec(`UPDATE auth_sessions SET expires_at = 1 WHERE device_name = 'Den TV'`); err != nil {
		t.Fatal(err)
	}
	f.refused("the TV's sign-in expired", f.command(f.adminTok, id, map[string]any{"type": "key", "key": "up"}), 404, "not_paired")
	tv.ev.ends("the TV's sign-in expired")
}

func TestRemoteHidesWhatTheControllerMayNotSee(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	tv := f.tv("pete", "Den TV")
	id := tv.pair(f.friendTok)
	watch := f.stream("/api/v1/remote/events", f.friendTok)
	tv.plays(f.movieID, "p1", 5000)
	for !strings.Contains(watch.next("devices", nil), "The Film") { // control: it is named while allowed
	}
	friend, err := f.srv.Auth.Authenticate(context.Background(), f.friendTok, "192.168.1.9")
	if err != nil {
		t.Fatal(err)
	}
	if err := f.srv.Admin.SetGrants(context.Background(), friend.User.ID, []int64{f.libraryID("TV")}); err != nil {
		t.Fatal(err)
	}
	var seen string
	for seen = watch.next("devices", nil); strings.Contains(seen, "The Film"); seen = watch.next("devices", nil) {
	}
	for name, body := range map[string]string{"stream": seen, "list": f.devices(f.friendTok)} {
		if !strings.Contains(body, `"id":"p1","state":"playing"`) {
			t.Errorf("%s: the transport is gone too: %s", name, body)
		}
		for _, leak := range []string{"The Film", "Commentary", "6000000", `"intro"`, fmt.Sprintf(`"id":%d,"kind"`, f.movieID), `"audio"]`, `"seek"`} {
			if strings.Contains(body, leak) {
				t.Errorf("%s tells of %s: %s", name, leak, body)
			}
		}
	}
	if r := f.command(f.friendTok, id, map[string]any{"type": "pause", "playback_id": "p1"}); r.code != 202 {
		t.Errorf("pause: %d %s", r.code, r.body)
	}
	f.refused("a track of a hidden title", f.command(f.friendTok, id, map[string]any{"type": "audio", "playback_id": "p1", "track_id": "a1"}), 409, "not_supported")
	f.refused("sending a hidden title", f.command(f.friendTok, id, map[string]any{"type": "open", "item_id": f.movieID}), 404, "not_found")

	// The other way round: the TV's profile may not see it.
	kidTV := f.tv("friend", "Guest TV")
	other := kidTV.pair(f.adminTok)
	f.refused("hidden from the TV", f.command(f.adminTok, other, map[string]any{"type": "open", "item_id": f.movieID}), 403, "not_allowed_on_tv")

	// Something that is not the library's looks just like something hidden,
	// and so does a session that is not the TV's own.
	tv.pair(f.adminTok)
	tv.report(map[string]any{"id": "p2", "session_id": f.session(tv.tok, f.episodeID), "state": "playing"})
	if d := f.devices(f.adminTok); !strings.Contains(d, "Pilot") {
		t.Errorf("control: the TV's own session has no title: %s", d)
	}
	tv.report(map[string]any{"id": "p3", "session_id": f.session(f.adminTok, f.episodeID), "state": "playing"})
	if d := f.devices(f.adminTok); strings.Contains(d, "Pilot") || !strings.Contains(d, `"id":"p3"`) {
		t.Errorf("a TV named another device's session: %s", d)
	}
}

func TestRemoteTransfer(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	a, b := f.tv("pete", "Den TV"), f.tv("pete", "Attic TV")
	phone := f.signIn("pete", "Phone")
	from, to := a.pair(phone), b.pair(phone)
	a.plays(f.movieID, "p1", 600_000)
	move := func() chan resp {
		out := make(chan resp, 1)
		go func() {
			out <- f.call("POST", fmt.Sprintf("/api/v1/remote/devices/%d/transfer", from), phone, freshCommand{"playback_id": "p1", "to": to})
		}()
		return out
	}
	answer := func(ok bool) remote.Command {
		t.Helper()
		var c remote.Command
		b.ev.next("command", &c)
		if c.Type != "open" || c.ItemID != f.movieID || *c.PositionMs < 600_000 || *c.PositionMs > 620_000 {
			t.Errorf("the target got %+v", c)
		}
		f.call("POST", "/api/v1/remote/tv/results", b.tok, map[string]any{"id": c.ID, "ok": ok})
		return c
	}
	// A source that cannot stop would play on beside the target.
	a.can = []string{"open", "pause"}
	a.plays(f.movieID, "p1", 600_000)
	f.refused("the source cannot stop", <-move(), 409, "not_supported")
	a.can = everything
	a.plays(f.movieID, "p1", 600_000)
	done := move()
	answer(false)
	f.refused("the target failed", <-done, 409, "tv_failed")
	// The target leaves half way.
	done = move()
	b.ev.next("command", nil)
	b.ev.cancel()
	f.refused("the target went away", <-done, 409, "tv_offline")
	b.connect()
	// Nothing told the source to stop: the next thing it hears is this pause.
	f.command(phone, from, map[string]any{"type": "pause", "playback_id": "p1"})
	var c remote.Command
	a.ev.next("command", &c)
	if c.Type != "pause" {
		t.Fatalf("the source got %q although the target never started", c.Type)
	}
	// Only the source knows whether it stopped: sent the stop, it may be stuck.
	for _, stops := range []bool{false, true} {
		done = move()
		answer(true)
		a.ev.next("command", &c)
		if c.Type != "stop" || c.PlaybackID != "p1" {
			t.Errorf("then the source got %+v", c)
		}
		if stops {
			a.report(nil)
		}
		if r := <-done; r.code != 200 || !strings.Contains(string(r.body), fmt.Sprintf(`"source_stopped":%t`, stops)) {
			t.Errorf("transfer, the source stops: %t: %d %s", stops, r.code, r.body)
		}
	}
}

// A restart forgets who is connected and what was on its way, never a pairing.
func TestRemoteSurvivesARestart(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	tv := f.tv("pete", "Den TV")
	phone := f.signIn("pete", "Phone")
	id := tv.pair(phone)
	watch := f.stream("/api/v1/remote/events", phone)

	// Stopping ends the streams. If it did not, Shutdown would wait for them.
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	if err := f.hs.Config.Shutdown(ctx); err != nil {
		t.Errorf("shutdown: %v", err)
	}
	tv.ev.ends("the server stopped")
	watch.ends("the server stopped")

	f.srv.RemoteHub, f.srv.RemoteCodes = &remote.Hub{Ping: 50 * time.Millisecond}, &remote.Codes{}
	f.h = f.srv.Handler()
	f.serve()
	f.refused("before the TV is back", f.command(phone, id, map[string]any{"type": "key", "key": "up"}), 409, "tv_offline")
	tv.connect()
	if r := f.command(phone, id, map[string]any{"type": "key", "key": "up"}); r.code != 202 {
		t.Errorf("after a restart: %d %s", r.code, r.body)
	}
	var c remote.Command
	if tv.ev.next("command", &c); c.Key != "up" {
		t.Errorf("the TV got %+v", c)
	}
}

// The server's read timeout is for requests; a stream outlives it. (net/http
// lifts it once the request is read. If that ever changes, this fails.)
func TestRemoteStreamOutlivesTheReadTimeout(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	tv := f.tv("pete", "Den TV")
	watch := f.stream("/api/v1/remote/events", f.adminTok)
	for end := time.Now().Add(1200 * time.Millisecond); time.Now().Before(end); {
		tv.ev.next("ping", nil)
		watch.next("ping", nil)
	}
}

// A phone that stops reading, its buffers full, holds up neither the TV's
// reports nor another phone. It is not cut off within this test, so if it did,
// nothing would let them go on.
func TestRemoteSlowReaderBlocksNobody(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	tv := f.tv("pete", "Den TV")
	stuck, phone := f.signIn("pete", "Stuck phone"), f.signIn("pete", "Phone")
	tv.pair(stuck)
	tv.pair(phone)
	conn, err := net.Dial("tcp", f.hs.Listener.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	if _, err := fmt.Fprintf(conn, "GET /api/v1/remote/events HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer %s\r\n\r\n", stuck); err != nil {
		t.Fatal(err)
	}
	watch := f.stream("/api/v1/remote/events", phone)
	session := f.session(tv.tok, f.movieID)
	var tracks []map[string]any
	for i := range 100 {
		tracks = append(tracks, map[string]any{"id": fmt.Sprint(i), "label": strings.Repeat("x", 400)})
	}
	const reports = 400 // 16 MB for the stuck phone, far past what the sockets hold
	for i := range reports {
		tv.report(map[string]any{"id": "p1", "session_id": session, "state": "playing", "position_ms": i, "audio": tracks})
	}
	for !strings.Contains(watch.next("devices", nil), fmt.Sprintf(`"position_ms":%d,`, reports-1)) {
	}
}

func TestRemoteNeverLogsCodesTextOrTitles(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	var mu sync.Mutex
	var logged bytes.Buffer
	f.srv.Log = slog.New(slog.NewTextHandler(writerFunc(func(p []byte) (int, error) {
		mu.Lock()
		defer mu.Unlock()
		return logged.Write(p)
	}), &slog.HandlerOptions{Level: slog.LevelDebug}))
	tv := f.tv("pete", "Den TV")
	phone := f.signIn("pete", "Phone")
	code := tv.code()
	f.call("POST", "/api/v1/remote/pair", phone, map[string]any{"code": "WRNG-CDXX"})
	r := f.call("POST", "/api/v1/remote/pair", phone, map[string]any{"code": code})
	var out struct{ Device struct{ ID int64 } }
	r.json(t, &out)
	tv.plays(f.movieID, "p1", 0)
	f.command(phone, out.Device.ID, map[string]any{"type": "text", "text": "private words"})
	f.command(phone, out.Device.ID, map[string]any{"type": "text", "text": "private words", "bogus": 1})
	f.command(phone, out.Device.ID, map[string]any{"type": "text", "text": strings.Repeat("private words", 50)})
	f.devices(phone)
	mu.Lock()
	defer mu.Unlock()
	log := logged.String()
	if !strings.Contains(log, "remote paired") || !strings.Contains(log, "/commands") {
		t.Fatalf("control: the log misses the pairing or the commands: %s", log)
	}
	for _, secret := range []string{code, strings.ReplaceAll(code, "-", ""), "WRNG", "private words", "The Film", "Commentary"} {
		if strings.Contains(log, secret) {
			t.Errorf("the log holds %q", secret)
		}
	}
}

type writerFunc func([]byte) (int, error)

func (w writerFunc) Write(p []byte) (int, error) { return w(p) }
