package live

import (
	"context"
	"database/sql"
	"database/sql/driver"
	"encoding/json"
	"fmt"
	"math/rand/v2"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"modernc.org/sqlite"

	"github.com/pete-builds/vcrx-media-server/server/internal/db/dbtest"
)

// programsRead counts the programmes SQLite looks at in a database whose
// programs table countPrograms has wrapped.
var programsRead atomic.Int64

func init() {
	sqlite.MustRegisterScalarFunction("test_count_program", 1, func(_ *sqlite.FunctionContext, args []driver.Value) (driver.Value, error) {
		programsRead.Add(1)
		return args[0], nil
	})
}

// countPrograms puts a view in the place of programs that counts each time a
// row's stop_ms is asked for. The view keeps the table's columns, so the code's
// own statements run on it unchanged and still use the table's index.
func countPrograms(t *testing.T, conn *sql.DB) {
	t.Helper()
	for _, q := range []string{
		`ALTER TABLE programs RENAME TO programs_table`,
		`CREATE VIEW programs AS SELECT id, channel_id, start_ms, test_count_program(stop_ms) AS stop_ms, title, sub_title, description,
			categories, episode, icon_url FROM programs_table`,
	} {
		if _, err := conn.Exec(q); err != nil {
			t.Fatal(err)
		}
	}
}

// rankedNowNext is NowNext as it was until 2026-12-29: it numbers every
// programme that has not ended. It is what the answers are compared with. Only
// the id in its order is new: it settles equal start times, which were left to
// SQLite.
func rankedNowNext(t *testing.T, conn *sql.DB, now int64, channels []Channel) {
	t.Helper()
	byID := map[int64]*Channel{}
	for i := range channels {
		byID[channels[i].ID] = &channels[i]
	}
	rows, err := conn.Query(`SELECT channel_id, rn, start_ms, stop_ms, title, sub_title, description, categories, episode,
			icon_url IS NOT NULL FROM (
			SELECT p.*, ROW_NUMBER() OVER (PARTITION BY p.channel_id ORDER BY p.start_ms, p.id) AS rn
			FROM programs p JOIN channels c ON c.id = p.channel_id
			WHERE c.enabled = 1 AND c.gone = 0 AND p.stop_ms > ?)
		WHERE rn <= 2 ORDER BY channel_id, rn`, now)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = rows.Close() }()
	for rows.Next() {
		var chID int64
		var rn int
		p, err := scanProgram(rows, &chID, &rn)
		if err != nil {
			t.Fatal(err)
		}
		c := byID[chID]
		if c == nil {
			continue
		}
		switch {
		case rn == 1 && p.Start <= now:
			c.Now = &p
		case c.Now != nil || rn == 1:
			if c.Next == nil {
				c.Next = &p
			}
		}
	}
	if err := rows.Err(); err != nil {
		t.Fatal(err)
	}
}

// addChannels lists n channels from one source and returns their ids.
func addChannels(t *testing.T, conn *sql.DB, n int) []int64 {
	t.Helper()
	ctx := context.Background()
	r := &Refresher{Store: &Store{DB: conn}, Log: quiet, Sources: []SourceSpec{{Name: "Free", Location: "/config/free.m3u"}}}
	if err := r.Register(ctx); err != nil {
		t.Fatal(err)
	}
	entries := make([]Entry, n)
	for i := range entries {
		entries[i] = Entry{Name: fmt.Sprintf("Sample %d", i), Number: fmt.Sprint(i + 1), URL: fmt.Sprintf("https://s.example/%d.m3u8", i)}
	}
	if err := r.Store.Sync(ctx, r.ids["Free"], entries); err != nil {
		t.Fatal(err)
	}
	chans, err := r.Store.Channels(ctx, true)
	if err != nil || len(chans) != n {
		t.Fatalf("%d channels, %v", len(chans), err)
	}
	ids := make([]int64, n)
	for i, c := range chans {
		ids[i] = c.ID
	}
	return ids
}

type slot struct{ start, stop int64 } // minutes from now

func addPrograms(t *testing.T, conn *sql.DB, now, channel int64, slots ...slot) {
	t.Helper()
	tx, err := conn.Begin()
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = tx.Rollback() }()
	for i, p := range slots {
		if _, err := tx.Exec(`INSERT INTO programs (channel_id, start_ms, stop_ms, title) VALUES (?, ?, ?, ?)`,
			channel, now+p.start*60000, now+p.stop*60000, fmt.Sprintf("%d: %d to %d", i, p.start, p.stop)); err != nil {
			t.Fatal(err)
		}
	}
	if err := tx.Commit(); err != nil {
		t.Fatal(err)
	}
}

func shown(p *Program) string {
	if p == nil {
		return "none"
	}
	return p.Title
}

func TestNowNextCases(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	now := guideAt.UnixMilli()
	cases := []struct {
		name      string
		slots     []slot
		now, next string
	}{
		{"one on, one after", []slot{{-90, -30}, {-30, 30}, {30, 60}, {60, 90}}, "1: -30 to 30", "2: 30 to 60"},
		{"no guide", nil, "none", "none"},
		{"all over", []slot{{-90, -30}, {-30, -10}}, "none", "none"},
		{"a gap now", []slot{{-90, -30}, {30, 60}, {60, 90}}, "none", "1: 30 to 60"},
		{"a gap after", []slot{{-30, 30}, {300, 360}}, "0: -30 to 30", "1: 300 to 360"},
		{"the last one", []slot{{-30, 30}}, "0: -30 to 30", "none"},
		{"starts this moment", []slot{{-30, 0}, {0, 30}}, "1: 0 to 30", "none"},
		{"overlapping", []slot{{-60, 60}, {-30, 30}, {60, 90}}, "0: -60 to 60", "1: -30 to 30"},
		{"a long one from long before", []slot{{-1200, 60}, {-90, -30}, {60, 90}}, "0: -1200 to 60", "2: 60 to 90"},
		{"equal starts", []slot{{-30, 30}, {-30, 60}, {60, 90}}, "0: -30 to 30", "1: -30 to 60"},
		{"equal starts ahead", []slot{{30, 60}, {30, 90}}, "none", "0: 30 to 60"},
		{"listed out of order", []slot{{60, 90}, {30, 60}, {-30, 30}}, "2: -30 to 30", "1: 30 to 60"},
	}
	conn := newDB(t)
	s := &Store{DB: conn, Now: func() time.Time { return guideAt }}
	ids := addChannels(t, conn, len(cases))
	for i, c := range cases {
		addPrograms(t, conn, now, ids[i], c.slots...)
	}
	chans, err := s.Channels(ctx, true)
	if err != nil {
		t.Fatal(err)
	}
	if err := s.NowNext(ctx, chans); err != nil {
		t.Fatal(err)
	}
	for i, c := range cases {
		if a, b := shown(chans[i].Now), shown(chans[i].Next); a != c.now || b != c.next {
			t.Errorf("%s: now %q next %q, want %q and %q", c.name, a, b, c.now, c.next)
		}
	}
}

// The same channels can be asked about again: what is over goes, and what was
// on does not turn into what is next.
func TestNowNextAgainOnTheSameChannels(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	conn := newDB(t)
	at := guideAt
	s := &Store{DB: conn, Now: func() time.Time { return at }}
	addPrograms(t, conn, guideAt.UnixMilli(), addChannels(t, conn, 1)[0], slot{-30, 30}, slot{30, 60})
	chans, err := s.Channels(ctx, true)
	if err != nil {
		t.Fatal(err)
	}
	for _, c := range []struct {
		after     time.Duration
		now, next string
	}{
		{0, "0: -30 to 30", "1: 30 to 60"},
		{0, "0: -30 to 30", "1: 30 to 60"},
		{40 * time.Minute, "1: 30 to 60", "none"},
		{41 * time.Minute, "1: 30 to 60", "none"},
		{70 * time.Minute, "none", "none"},
	} {
		at = guideAt.Add(c.after)
		if err := s.NowNext(ctx, chans); err != nil {
			t.Fatal(err)
		}
		if a, b := shown(chans[0].Now), shown(chans[0].Next); a != c.now || b != c.next {
			t.Errorf("%v on: now %q next %q, want %q and %q", c.after, a, b, c.now, c.next)
		}
	}
}

// The answer is the one the ranking of the whole guide gave, on guides made at
// random with gaps, overlaps, equal starts, and channels turned off or gone.
func TestNowNextAgreesWithRankingTheWholeGuide(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	now := guideAt.UnixMilli()
	for seed := range uint64(12) {
		rnd := rand.New(rand.NewPCG(seed, 1)) //nolint:gosec // a repeatable guide, not a secret
		conn := newDB(t)
		s := &Store{DB: conn, Now: func() time.Time { return guideAt }}
		for i, id := range addChannels(t, conn, 40) {
			var slots []slot
			for at := int64(-1500); at < 600 && i%8 != 7; {
				length := 15 * (1 + rnd.Int64N(12))
				slots = append(slots, slot{at, at + length})
				// On to the end, or a gap, an overlap, or the same start again.
				at += []int64{length, length, length, length + 45, length / 2, 0}[rnd.IntN(6)]
			}
			rnd.Shuffle(len(slots), func(a, b int) { slots[a], slots[b] = slots[b], slots[a] })
			addPrograms(t, conn, now, id, slots...)
			if i%10 == 3 {
				if _, err := conn.Exec(`UPDATE channels SET enabled = 0 WHERE id = ?`, id); err != nil {
					t.Fatal(err)
				}
			}
			if i%10 == 6 {
				if _, err := conn.Exec(`UPDATE channels SET gone = 1 WHERE id = ?`, id); err != nil {
					t.Fatal(err)
				}
			}
		}
		// Every channel, the hidden ones too: they must stay without a programme.
		got, err := s.AllChannels(ctx)
		if err != nil {
			t.Fatal(err)
		}
		want, err := s.AllChannels(ctx)
		if err != nil {
			t.Fatal(err)
		}
		if err := s.NowNext(ctx, got); err != nil {
			t.Fatal(err)
		}
		rankedNowNext(t, conn, now, want)
		filled := 0
		for i := range want {
			a, _ := json.Marshal(got[i])
			b, _ := json.Marshal(want[i])
			if string(a) != string(b) {
				t.Errorf("seed %d, channel %d:\n got %s\nwant %s", seed, i, a, b)
			}
			if want[i].Now != nil && want[i].Next != nil {
				filled++
			}
			if hidden := i%10 == 3 || i%10 == 6; hidden && (got[i].Now != nil || got[i].Next != nil) {
				t.Errorf("seed %d: hidden channel %d has a programme", seed, i)
			}
		}
		if filled < 15 {
			t.Fatalf("seed %d: only %d channels had both, so little was compared", seed, filled)
		}
	}
}

// The channel list is asked for by every IPTV page every minute, so what it
// reads must not grow with how far ahead the guide goes.
func TestNowNextReadsNoMoreOfALongGuide(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	const channels, behind = 20, 24
	conn := newDB(t)
	ids := addChannels(t, conn, channels)
	for _, id := range ids {
		var slots []slot
		for at := int64(-behind * 60); at < 14*24*60; at += 60 { // by the hour, as far as a guide is kept
			slots = append(slots, slot{at - 30, at + 30})
		}
		addPrograms(t, conn, guideAt.UnixMilli(), id, slots...)
	}
	recorded, rec := dbtest.Record(t, conn)
	s := &Store{DB: recorded, Now: func() time.Time { return guideAt }}
	chans, err := s.Channels(ctx, true)
	if err != nil {
		t.Fatal(err)
	}
	runs := rec.During(func() { err = s.NowNext(ctx, chans) })
	if err != nil || len(runs) != 1 {
		t.Fatalf("%d statements, %v; want one", len(runs), err)
	}
	if plan := strings.Join(rec.Plan(t, runs[0]), "\n"); !strings.Contains(plan, "programs_by_channel (channel_id=?)") || strings.Contains(plan, "SCAN p") {
		t.Errorf("does not go channel by channel:\n%s", plan)
	}

	countPrograms(t, conn)
	count := func(f func()) int64 {
		programsRead.Store(0)
		f()
		return programsRead.Load()
	}
	got := count(func() { err = s.NowNext(ctx, chans) })
	if err != nil || chans[0].Now == nil || chans[0].Next == nil {
		t.Fatalf("on the counted table: %v, %+v", err, chans[0])
	}
	// What has ended, the two found, and those two read again for the answer.
	if limit := int64(channels * (behind + 4)); got == 0 || got > limit {
		t.Errorf("read %d programmes, want at most %d", got, limit)
	}
	// The control: ranking the guide reads all of it, and the count shows that.
	if all, total := count(func() { rankedNowNext(t, conn, guideAt.UnixMilli(), chans) }), int64(channels*15*24); all < total {
		t.Errorf("ranking the guide counted %d programmes of %d, so the count proves nothing", all, total)
	}
}
