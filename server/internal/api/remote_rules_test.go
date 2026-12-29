package api

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/admin"
	"github.com/pete-builds/vcrx-media-server/server/internal/auth"
	"github.com/pete-builds/vcrx-media-server/server/internal/db/dbtest"
	"github.com/pete-builds/vcrx-media-server/server/internal/remote"
)

func (f *remoteFixture) userID(name string) int64 {
	f.t.Helper()
	var id int64
	if err := f.db.QueryRow(`SELECT id FROM users WHERE username = ?`, name).Scan(&id); err != nil {
		f.t.Fatal(err)
	}
	return id
}

// limits replaces a user's rules and libraries.
func (f *remoteFixture) limits(user string, p admin.UserPolicy, libraries ...string) {
	f.t.Helper()
	p.AllowTranscode = true
	ids := []int64{}
	for _, l := range libraries {
		ids = append(ids, f.libraryID(l))
	}
	if err := f.srv.Admin.SetPolicy(context.Background(), f.userID(user), p); err != nil {
		f.t.Fatal(err)
	}
	if err := f.srv.Admin.SetGrants(context.Background(), f.userID(user), ids); err != nil {
		f.t.Fatal(err)
	}
}

// A controller that may see less than the TV shows must not look around on it.
func TestRemoteBrowsingNeedsAllTheTVShows(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	f.profile(map[string]any{"name": "Sam"})
	household := func(user string, in bool) {
		t.Helper()
		if _, err := f.db.Exec(`UPDATE users SET household = ? WHERE username = ?`, in, user); err != nil {
			t.Fatal(err)
		}
	}
	household("friend", true)
	f.limits("Sam", admin.UserPolicy{}, "Movies", "TV")
	f.limits("friend", admin.UserPolicy{}, "Movies", "TV")
	phone := f.signIn("friend", "Phone")
	samTV, adminTV, ownTV := f.tv("Sam", "Sam's TV"), f.tv("pete", "Den TV"), f.tv("friend", "Friend's TV")
	sam, den, own := samTV.pair(phone), adminTV.pair(phone), ownTV.pair(phone)
	adminOnSam := samTV.pair(f.adminTok)
	for _, tv := range []*fakeTV{samTV, adminTV, ownTV} {
		tv.plays(f.movieID, "p1", 0)
	}

	browse := func(what, tok string, id int64, ok bool) {
		t.Helper()
		for _, c := range []map[string]any{{"type": "key", "key": "up"}, {"type": "text", "text": "words"}} {
			r := f.command(tok, id, c)
			if ok && r.code != 202 {
				t.Errorf("%s: %s refused: %d %s", what, c["type"], r.code, r.body)
			} else if !ok {
				f.refused(what+": "+c["type"].(string), r, 403, "no_browsing")
			}
		}
		// What the client is told matches, and transport works either way.
		var list struct{ Devices []remoteDeviceJSON }
		f.call("GET", "/api/v1/remote/devices", tok, nil).json(t, &list)
		for _, d := range list.Devices {
			can := " " + strings.Join(d.Can, " ") + " "
			if d.ID == id && (strings.Contains(can, " key ") != ok || strings.Contains(can, " text ") != ok ||
				!strings.Contains(can, " open ") || !strings.Contains(can, " pause ") || !strings.Contains(can, " volume ")) {
				t.Errorf("%s: can is %s", what, can)
			}
		}
		if r := f.command(tok, id, map[string]any{"type": "pause", "playback_id": "p1"}); r.code != 202 {
			t.Errorf("%s: pause: %d %s", what, r.code, r.body)
		}
	}
	browse("equal libraries", phone, sam, true)
	browse("every library there is, on an admin's TV with its Activity", phone, den, false)
	browse("own TV", phone, own, true)
	browse("an admin", f.adminTok, adminOnSam, true)

	f.limits("friend", admin.UserPolicy{}, "Movies")
	browse("fewer libraries", phone, sam, false)
	browse("own TV with fewer libraries", phone, own, true)

	res := "1080p"
	f.limits("friend", admin.UserPolicy{MaxResolution: &res}, "Movies", "TV")
	browse("a lower resolution limit", phone, sam, false)
	f.limits("Sam", admin.UserPolicy{MaxResolution: &res}, "Movies", "TV")
	browse("the same resolution limit", phone, sam, true)
	lower := "720p"
	f.limits("friend", admin.UserPolicy{MaxResolution: &lower}, "Movies", "TV")
	browse("two limits, the phone's lower", phone, sam, false)

	// What has a permission of its own: IPTV, and the household's friends' servers.
	f.limits("friend", admin.UserPolicy{}, "Movies", "TV")
	f.limits("Sam", admin.UserPolicy{AllowLiveTV: true}, "Movies", "TV")
	browse("no IPTV, on a TV with it", phone, sam, false)
	f.limits("friend", admin.UserPolicy{AllowLiveTV: true}, "Movies", "TV")
	browse("IPTV on both", phone, sam, true)
	browse("all but Activity, on an admin's TV", phone, den, false)
	household("friend", false)
	browse("outside the household, on its TV", phone, sam, false)
	household("pete", false)
	browse("an admin outside the household, on its TV", f.adminTok, adminOnSam, false)
	household("Sam", false)
	browse("nobody in the household", phone, sam, true)
	household("pete", true)

	f.limits("friend", admin.UserPolicy{DenyLabels: []string{"Horror"}}, "Movies", "TV")
	f.refused("denied labels", f.command(phone, sam, map[string]any{"type": "pause", "playback_id": "p1"}), 404, "not_paired")
	f.refused("denied labels, pairing", f.call("POST", "/api/v1/remote/pair", phone, map[string]any{"code": samTV.code()}), 403, "profile_not_allowed")
	browse("own TV with denied labels", phone, own, true)

	// The same cap is not the same view: a kid's also hides unrated episodes.
	rating := "PG"
	f.limits("Sam", admin.UserPolicy{MaxContentRating: &rating}, "Movies", "TV")
	f.limits("friend", admin.UserPolicy{MaxContentRating: &rating}, "Movies", "TV")
	if _, err := f.db.Exec(`UPDATE users SET kid = 1 WHERE username = 'friend'`); err != nil {
		t.Fatal(err)
	}
	f.refused("a kid under the TV's own cap", f.call("POST", "/api/v1/remote/pair", phone, map[string]any{"code": samTV.code()}), 403, "profile_not_allowed")
	f.limits("friend", admin.UserPolicy{}, "Movies", "TV")
	f.refused("a kid with no cap", f.call("POST", "/api/v1/remote/pair", phone, map[string]any{"code": samTV.code()}), 403, "profile_not_allowed")
}

// The database gives a deleted sign-in's id to the next one.
func TestRemoteCodeIsForOneSignInOnly(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	phone := f.signIn("pete", "Phone")
	idOf := func(tok string) int64 {
		t.Helper()
		s, err := f.srv.Auth.Authenticate(context.Background(), tok, "192.168.1.9")
		if err != nil {
			t.Fatal(err)
		}
		return s.ID
	}
	tv := f.tv("pete", "Den TV")
	code, id := tv.code(), idOf(tv.tok)
	// As a changed password does it: without a word to the remote.
	if _, err := f.db.Exec(`DELETE FROM auth_sessions WHERE id = ?`, id); err != nil {
		t.Fatal(err)
	}
	other := f.signIn("pete", "Another device")
	if got := idOf(other); got != id {
		t.Fatalf("control: the id was not used again (%d, then %d)", id, got)
	}
	f.refused("an old TV's code", f.call("POST", "/api/v1/remote/pair", phone, map[string]any{"code": code}), 404, "code_not_found")
	if d := f.devices(phone); !strings.Contains(d, `"devices":[]`) {
		t.Errorf("paired with whoever got the id: %s", d)
	}
	// Nor is the new sign-in taken for the TV that had the id.
	if r := f.call("PUT", tvStatePath, other, map[string]any{"connection": tv.conn, "seq": 9, "can": everything}); r.code != 409 {
		t.Errorf("the new sign-in reports as the old TV: %d %s", r.code, r.body)
	}
}

// Starting a title takes a while. If the first TV removes the phone in that
// time, or the phone's sign-in ends, the first TV is left alone.
func TestRemoteTransferAsksAgainBeforeStopping(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	a, b := f.tv("pete", "Den TV"), f.tv("pete", "Attic TV")
	for how, end := range map[string]func(phone string, from int64){
		"unpaired": func(_ string, from int64) {
			f.call("DELETE", fmt.Sprintf("/api/v1/remote/tv/phones/%d", from), a.tok, nil)
		},
		"signed out":  func(phone string, _ int64) { f.call("POST", "/api/v1/auth/logout", phone, nil) },
		"still there": func(string, int64) {},
	} {
		phone := f.signIn("pete", "Phone")
		from, to := a.pair(phone), b.pair(phone)
		a.plays(f.movieID, "p-"+how, 1000)
		done := make(chan resp, 1)
		go func() {
			done <- f.call("POST", fmt.Sprintf("/api/v1/remote/devices/%d/transfer", from), phone, freshCommand{"playback_id": "p-" + how, "to": to})
		}()
		var c remote.Command
		b.ev.next("command", &c)
		end(phone, from)
		f.call("POST", "/api/v1/remote/tv/results", b.tok, map[string]any{"id": c.ID, "ok": true})
		if how == "still there" {
			if a.ev.next("command", &c); c.Type != "stop" {
				t.Errorf("the first TV got %+v", c)
			}
			a.report(nil)
		}
		want := fmt.Sprintf(`"source_stopped":%t`, how == "still there")
		if r := <-done; r.code != 200 || !strings.Contains(string(r.body), want) {
			t.Errorf("%s: %d %s, want %s", how, r.code, r.body, want)
		}
	}
}

// A command can wait behind a slow TV while what allowed it ends. These are
// queued after the end, which comes to the same without the wait.
func TestRemoteCommandsEndWithTheirPairing(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	key := func(tok string) auth.SessionKey {
		t.Helper()
		s, err := f.srv.Auth.Authenticate(context.Background(), tok, "192.168.1.9")
		if err != nil {
			t.Fatal(err)
		}
		return s.Key
	}
	tv := f.tv("pete", "Den TV")
	other := f.signIn("pete", "Another phone")
	otherID := tv.pair(other)
	command := func(kind string, id int64) remote.Command {
		c := remote.Command{ID: "waiting-" + kind, Type: kind, ExpiresAt: time.Now().Add(15 * time.Second).UnixMilli(), Pairing: id}
		if kind == remote.Open {
			c.ItemID = f.movieID
		} else {
			c.Key = "up"
		}
		return c
	}
	for how, end := range map[string]func(phone string, id int64){
		"unpaired": func(phone string, id int64) {
			f.call("DELETE", fmt.Sprintf("/api/v1/remote/devices/%d", id), phone, nil)
		},
		"signed out": func(phone string, _ int64) { f.call("POST", "/api/v1/auth/logout", phone, nil) },
		"password changed": func(string, int64) {
			if _, err := f.db.Exec(`DELETE FROM auth_sessions WHERE device_name = 'Phone'`); err != nil {
				t.Fatal(err)
			}
		},
	} {
		phone := f.signIn("pete", "Phone")
		id, from := tv.pair(phone), key(phone)
		end(phone, id)
		if err := f.srv.RemoteHub.Send(from, key(tv.tok), command(remote.Key, id), false); err != nil {
			t.Fatalf("%s: %v", how, err)
		}
		// Whoever waits for an answer hears at once that it will not play.
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		if a, err := f.srv.RemoteHub.Ask(ctx, from, key(tv.tok), command(remote.Open, id)); err != nil || a.OK {
			t.Errorf("%s: the title sent: %+v, %v", how, a, err)
		}
		cancel()
		f.command(other, otherID, map[string]any{"type": "key", "key": "down"})
		var c remote.Command
		if tv.ev.next("command", &c); c.Key != "down" {
			t.Errorf("%s: the TV still got %+v", how, c)
		}
	}
	// One that may not look around on the TV by now.
	guest := f.signIn("friend", "Guest phone")
	id := tv.pair(guest)
	if err := f.srv.RemoteHub.Send(key(guest), key(tv.tok), command(remote.Key, id), false); err != nil {
		t.Fatal(err)
	}
	f.command(other, otherID, map[string]any{"type": "key", "key": "down"})
	var c remote.Command
	if tv.ev.next("command", &c); c.Key != "down" {
		t.Errorf("the TV was moved about by a guest: %+v", c)
	}
}

// Every key press asks whether it is allowed: that must not cost more with
// every TV that is paired.
func TestRemoteAKeyPressLooksAtOneTV(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	ctx := context.Background()
	conn, rec := dbtest.Record(t, f.db)
	f.srv.DB, f.srv.Remotes = conn, &remote.Store{DB: conn}
	signIn := func(user, device string) auth.Session {
		_, s, err := f.srv.Auth.SignInAs(ctx, user, deviceJSON{Name: device}.device(), "192.168.1.9")
		if err != nil {
			t.Fatal(err)
		}
		return s
	}
	phone := signIn("pete", "Phone")
	var id int64
	asks := func() int {
		tv := signIn("friend", "TV")
		p, err := f.srv.Remotes.Pair(ctx, remote.TVIdentity{Session: tv.Key, UserID: tv.User.ID}, phone)
		if err != nil {
			t.Fatal(err)
		}
		id = p.ID
		return len(rec.During(func() {
			if _, err := f.srv.remoteOf(ctx, phone.Key, id); err != nil {
				t.Fatal(err)
			}
		}))
	}
	one := asks()
	for range 4 {
		asks()
	}
	if six := asks(); one == 0 || six != one {
		t.Errorf("%d statements with one TV, %d with six", one, six)
	}
	if _, err := f.srv.remoteOf(ctx, signIn("pete", "Another phone").Key, id); !errors.Is(err, remote.ErrNotPaired) {
		t.Errorf("another phone's pairing: %v", err)
	}
}

// A pick for kids or several people starts nothing by itself after it. The TV
// has to be told, also when the title moves on to another one.
func TestRemoteAPickPlaysAloneWhereverItGoes(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	a, b := f.tv("pete", "Den TV"), f.tv("pete", "Attic TV")
	phone := f.signIn("pete", "Phone")
	from, to := a.pair(phone), b.pair(phone)
	// opened is what a TV is told when send makes it start the episode.
	opened := func(tv *fakeTV, send func()) map[string]any {
		t.Helper()
		done := make(chan struct{})
		go func() { defer close(done); send() }()
		var c map[string]any
		tv.ev.next("command", &c)
		f.call("POST", "/api/v1/remote/tv/results", tv.tok, map[string]any{"id": c["id"], "ok": true})
		<-done
		return c
	}
	for _, just := range []bool{true, false} {
		c := map[string]any{"type": "open", "item_id": f.episodeID}
		report := map[string]any{"id": fmt.Sprint("p", just), "session_id": f.session(a.tok, f.episodeID), "state": "playing"}
		if just {
			c["just_this"], report["just_this"] = true, true
		}
		if got := opened(a, func() { f.command(phone, from, c) }); (got["just_this"] == true) != just {
			t.Errorf("sent with just_this %t, the TV was told %v", just, got)
		}
		a.report(report)
		if got := strings.Contains(f.devices(phone), `"just_this":true`); got != just {
			t.Errorf("the phone is told %t of a title that plays alone: %t", got, just)
		}
		got := opened(b, func() {
			f.call("POST", fmt.Sprintf("/api/v1/remote/devices/%d/transfer", from), phone, freshCommand{"playback_id": report["id"], "to": to})
		})
		if (got["just_this"] == true) != just {
			t.Errorf("moved with just_this %t, the second TV was told %v", just, got)
		}
		a.ev.next("command", nil) // the stop
	}
}

// A phone that goes to sleep half way does not leave both TVs playing.
func TestRemoteTransferOutlivesThePhone(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	a, b := f.tv("pete", "Den TV"), f.tv("pete", "Attic TV")
	phone := f.signIn("pete", "Phone")
	from, to := a.pair(phone), b.pair(phone)
	a.plays(f.movieID, "p1", 1000)
	body, err := json.Marshal(freshCommand{"playback_id": "p1", "to": to})
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	req, err := http.NewRequestWithContext(ctx, "POST", fmt.Sprintf("%s/api/v1/remote/devices/%d/transfer", f.hs.URL, from), bytes.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	req.Header.Set("Authorization", "Bearer "+phone)
	req.Header.Set("Content-Type", "application/json")
	gone := make(chan struct{})
	go func() {
		defer close(gone)
		if res, err := http.DefaultTransport.RoundTrip(req); err == nil {
			_ = res.Body.Close()
		}
	}()
	var c remote.Command
	b.ev.next("command", &c)
	cancel()
	<-gone
	time.Sleep(200 * time.Millisecond) // for the server to notice
	f.call("POST", "/api/v1/remote/tv/results", b.tok, map[string]any{"id": c.ID, "ok": true})
	if a.ev.next("command", &c); c.Type != "stop" {
		t.Errorf("the first TV got %+v", c)
	}
}

// Pairing again spends the TV's code, so the TV must hear of it to show a new one.
func TestRemoteTVHearsOfAPhoneThatPairsAgain(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	var ms atomic.Int64 // both pairings can fall in one millisecond
	ms.Store(time.Now().UnixMilli())
	f.srv.Remotes.Now = func() time.Time { return time.UnixMilli(ms.Load()) }
	f.serve()
	tv := f.tv("pete", "Den TV")
	phone := f.signIn("pete", "Phone")
	var first, again struct{ Phones []remotePhoneJSON }
	tv.pair(phone)
	tv.ev.next("phones", &first)
	ms.Add(1)
	tv.pair(phone)
	tv.ev.next("phones", &again)
	if len(again.Phones) != 1 || again.Phones[0].ID != first.Phones[0].ID || again.Phones[0].PairedAt <= first.Phones[0].PairedAt {
		t.Errorf("the TV was told %+v, then %+v", first, again)
	}
}

// A phone that goes without unpairing leaves the TV's list all the same.
func TestRemoteTVHearsOfPhonesThatAreGone(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	f.profile(map[string]any{"name": "Sam"})
	tv := f.tv("pete", "Den TV")
	phones := func(want int) {
		t.Helper()
		var list struct{ Phones []remotePhoneJSON }
		if tv.ev.next("phones", &list); len(list.Phones) != want {
			t.Errorf("the TV lists %d phones, want %d", len(list.Phones), want)
		}
	}
	for how, end := range map[string]func(phone string){
		"signed out": func(phone string) { f.call("POST", "/api/v1/auth/logout", phone, nil) },
		"switched":   func(phone string) { f.switchTo(phone, "Sam", nil) },
		"expired": func(string) {
			if _, err := f.db.Exec(`UPDATE auth_sessions SET expires_at = 1 WHERE device_name = 'Phone'`); err != nil {
				t.Fatal(err)
			}
		},
		"password changed": func(string) {
			if _, err := f.db.Exec(`DELETE FROM auth_sessions WHERE device_name = 'Phone'`); err != nil {
				t.Fatal(err)
			}
		},
	} {
		phone := f.signIn("pete", "Phone")
		tv.pair(phone)
		phones(1)
		t.Log(how)
		end(phone)
		phones(0)
	}
}

// Expired phones wait for the hourly clean-up; they take no one's place.
func TestRemotePairingLimitCountsLivePhones(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	tv := f.tv("pete", "Den TV")
	s, err := f.srv.Auth.Authenticate(context.Background(), tv.tok, "192.168.1.9")
	if err != nil {
		t.Fatal(err)
	}
	pair := func(device string) error {
		c, err := f.srv.Auth.Authenticate(context.Background(), f.signIn("pete", device), "192.168.1.9")
		if err != nil {
			t.Fatal(err)
		}
		_, err = f.srv.Remotes.Pair(context.Background(), remote.TVIdentity{Session: s.Key, UserID: s.User.ID}, c)
		return err
	}
	for i := range remote.MaxPairings {
		if err := pair(fmt.Sprint("Phone ", i)); err != nil {
			t.Fatal(err)
		}
	}
	if err := pair("One more"); err != remote.ErrTooManyPairings { //nolint:errorlint // returned as is
		t.Fatalf("control: over the limit: %v", err)
	}
	if _, err := f.db.Exec(`UPDATE auth_sessions SET expires_at = ? WHERE device_name = 'Phone 3'`, time.Now().UnixMilli()-1); err != nil {
		t.Fatal(err)
	}
	if err := pair("Newcomer"); err != nil {
		t.Errorf("an expired phone holds a place: %v", err)
	}
}

// One device can be a TV and control another. Turning the first off does not
// let a press on the second count twice.
func TestRemoteOffKeepsWhatTheTVControls(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	both, other := f.tv("pete", "Den TV"), f.tv("pete", "Attic TV")
	id := other.pair(both.tok)
	press := map[string]any{"id": "one-press-only", "expires_at": time.Now().Add(25 * time.Second).UnixMilli(), "type": "key", "key": "up"}
	path := fmt.Sprintf("/api/v1/remote/devices/%d/commands", id)
	if r := f.call("POST", path, both.tok, press); r.code != 202 {
		t.Fatalf("control: %d %s", r.code, r.body)
	}
	if r := f.call("DELETE", "/api/v1/remote/tv", both.tok, nil); r.code != 204 {
		t.Fatalf("off: %d", r.code)
	}
	both.ev.ends("remote control was turned off")
	f.refused("the same press again", f.call("POST", path, both.tok, press), 409, "duplicate_command")
}

// A switch whose new sign-in ends before the phones have moved: SQLite gives its
// row id to the next sign-in, which is some other device.
func TestRemotePairingsNeverMoveToAnotherSignIn(t *testing.T) {
	t.Parallel()
	f := newRemoteFixture(t)
	ctx := context.Background()
	tv := f.tv("pete", "Den TV")
	phone := f.signIn("pete", "Phone")
	id := tv.pair(phone)
	old, err := f.srv.Auth.Authenticate(ctx, tv.tok, "192.168.1.9")
	if err != nil {
		t.Fatal(err)
	}
	newSignIn := func(device string) auth.Session {
		_, s, err := f.srv.Auth.SignInAs(ctx, "pete", deviceJSON{Name: device}.device(), "192.168.1.9")
		if err != nil {
			t.Fatal(err)
		}
		return s
	}
	onTV := func() string {
		p, err := f.srv.Remotes.Get(ctx, id)
		if err != nil {
			t.Fatal(err)
		}
		return p.TV.Device
	}

	gone := newSignIn("Den TV, switched")
	if _, err := f.db.Exec(`DELETE FROM auth_sessions WHERE id = ?`, gone.ID); err != nil {
		t.Fatal(err)
	}
	if other := newSignIn("Study laptop"); other.ID != gone.ID {
		t.Fatalf("the row id was not used again (%d, then %d), so this proves nothing", gone.ID, other.ID)
	}
	f.srv.carryRemotes(ctx, old.Key, gone)
	if on := onTV(); on != "Den TV" {
		t.Errorf("the phone now controls %q", on)
	}
	// Nor to a sign-in that is another person's.
	wrong := newSignIn("Den TV, switched again")
	wrong.User.ID = f.userID("friend")
	if err := f.srv.Remotes.Move(ctx, id, remote.TVIdentity{Session: wrong.Key, UserID: wrong.User.ID}); !errors.Is(err, remote.ErrNotPaired) {
		t.Errorf("moved to another person's sign-in: %v", err)
	}
	f.srv.carryRemotes(ctx, old.Key, newSignIn("Den TV, at last"))
	if on := onTV(); on != "Den TV, at last" {
		t.Errorf("control: after a switch the phone controls %q", on)
	}
}
