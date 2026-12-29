package api

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/remote"
)

// freshCommand is a command body that is new, and not yet expired, each time
// the walk sends it.
type freshCommand map[string]any

var walkCommands = make(chan int, 1)

func init() { walkCommands <- 0 }

func (c freshCommand) MarshalJSON() ([]byte, error) {
	n := <-walkCommands + 1
	walkCommands <- n
	out := map[string]any{"id": fmt.Sprintf("walk-command-%d", n), "expires_at": time.Now().Add(20 * time.Second).UnixMilli()}
	for k, v := range c {
		out[k] = v
	}
	return json.Marshal(out)
}

// remoteProbes cover the phone remote. The friend's own phone is paired with
// two of the friend's own TVs, one of them playing a title about to be hidden:
// the device list stops naming it, and it can be neither sent to a TV nor
// moved to the other one. Another person's pairing is refused in both phases.
func (w *walkFixture) remoteProbes() []probe {
	t := w.t
	t.Helper()
	var name string
	if err := w.db.QueryRow(`SELECT username FROM users WHERE id = ?`, w.friendID).Scan(&name); err != nil {
		t.Fatal(err)
	}
	signIn := func(user string) (string, int64) {
		tok, sess, err := w.srv.Auth.SignInAs(context.Background(), user, deviceJSON{Name: "Walk TV"}.device(), "192.168.1.9")
		if err != nil {
			t.Fatal(err)
		}
		return tok, sess.ID
	}
	tv1, s1 := signIn(name)
	_, s2 := signIn(name)
	adminTV, s3 := signIn("pete")
	_ = adminTV
	friend, err := w.srv.Auth.Authenticate(context.Background(), w.friendTok, "192.168.1.9")
	if err != nil {
		t.Fatal(err)
	}
	owner, err := w.srv.Auth.Authenticate(context.Background(), w.adminTok, "192.168.1.9")
	if err != nil {
		t.Fatal(err)
	}
	playing := w.startSession(tv1, w.horrorMovie, nil)
	const one, two, others = 901, 902, 903
	// Both TVs connected and answering for the length of one call.
	ready := func(t *testing.T) func() {
		t.Helper()
		for id, ends := range map[int64][2]int64{one: {s1, friend.ID}, two: {s2, friend.ID}, others: {s3, owner.ID}} {
			if _, err := w.db.Exec(`INSERT OR IGNORE INTO remote_pairings (id, tv_session_id, controller_session_id, created_at) VALUES (?, ?, ?, 0)`,
				id, ends[0], ends[1]); err != nil {
				t.Fatal(err)
			}
		}
		for _, s := range []int64{s1, s2} {
			key := w.sessionKey(s)
			tv, err := w.srv.RemoteHub.ConnectTV(key, w.friendID)
			if err != nil {
				t.Fatal(err)
			}
			st := remote.State{Connection: tv.Connection, Can: []string{remote.Open, remote.Pause, remote.Stop}}
			item := int64(0)
			if s == s1 {
				st.Playback, item = &remote.Playback{ID: "p1", SessionID: playing, State: "playing"}, w.horrorMovie
			}
			if err := w.srv.RemoteHub.Report(key, st, item); err != nil {
				t.Fatal(err)
			}
			go func() {
				for {
					select {
					case <-tv.Done():
						return
					case c := <-tv.Commands():
						w.srv.RemoteHub.Answered(key, c.ID, remote.Answer{OK: true})
					}
				}
			}()
		}
		return func() { w.srv.RemoteHub.Drop(w.sessionKey(s1)); w.srv.RemoteHub.Drop(w.sessionKey(s2)) }
	}
	var ps []probe
	for _, item := range []int64{w.vaultMovie, w.horrorMovie, w.ratedMovie, w.horrorEpisode, w.strictEpisode} {
		ps = append(ps, at("POST /api/v1/remote/devices/{pairing_id}/commands", one).with(freshCommand{"type": "open", "item_id": item}))
	}
	ps = append(ps,
		at("GET /api/v1/remote/devices").hides("Zebra Night"),
		at("POST /api/v1/remote/devices/{pairing_id}/transfer", one).with(freshCommand{"playback_id": "p1", "to": two}),
		at("DELETE /api/v1/remote/devices/{pairing_id}", others).ownedBy(w.adminTok),
		at("DELETE /api/v1/remote/tv/phones/{pairing_id}", others).ownedBy(adminTV),
	)
	for i := range ps {
		ps[i] = ps[i].after(ready)
	}
	return ps
}

// The commands the walk sends would prove nothing if any answer passed: a
// title both ends may see is sent, and refused only for being hidden.
func TestRemoteWalkControl(t *testing.T) {
	t.Parallel()
	w := newWalkFixture(t)
	w.become("user")
	w.open()
	for _, p := range w.remoteProbes() {
		if p.route != "POST /api/v1/remote/devices/{pairing_id}/commands" {
			continue
		}
		restore := p.prep(t)
		if r := w.do(p.method(), p.path, w.friendTok, p.body); r.code != http.StatusNoContent {
			t.Errorf("open: %d %s", r.code, r.body)
		}
		restore()
	}
}
