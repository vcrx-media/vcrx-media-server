package main

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"log/slog"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/db"
	"github.com/pete-builds/vcrx-media-server/server/internal/remux"
)

func withStdin(t *testing.T, input string) {
	t.Helper()
	r, w, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	if _, err := w.WriteString(input); err != nil {
		t.Fatal(err)
	}
	_ = w.Close()
	old := os.Stdin
	os.Stdin = r
	t.Cleanup(func() { os.Stdin = old; _ = r.Close() })
}

// Run over ssh without -t, the CLI sees an empty stdin. It must say so instead of
// reporting a too-short password (seen on 2026-10-30).
func TestReadPasswordEmptyStdin(t *testing.T) {
	withStdin(t, "")
	if _, err := readPassword("Password: "); err == nil || !strings.Contains(err.Error(), "interactive terminal") {
		t.Fatalf("err = %v", err)
	}
}

func TestReadPasswordPiped(t *testing.T) {
	withStdin(t, "correct horse\r\n")
	pw, err := readPassword("Password: ")
	if err != nil || pw != "correct horse" {
		t.Fatalf("got %q, %v", pw, err)
	}
}

func TestWatchExportLines(t *testing.T) {
	ctx := context.Background()
	conn, err := db.Open(filepath.Join(t.TempDir(), "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	if _, err := db.Migrate(ctx, conn, "", slog.New(slog.NewTextHandler(io.Discard, nil))); err != nil {
		t.Fatal(err)
	}
	for _, q := range []string{
		`INSERT INTO libraries (id, name, kind, root_path, created_at, updated_at) VALUES (1, 'Movies', 'movie', '/media/Movies', 0, 0)`,
		`INSERT INTO libraries (id, name, kind, root_path, created_at, updated_at) VALUES (2, 'Docs', 'movie', '/media/Docs', 0, 0)`,
		`INSERT INTO items (library_id, kind, group_key, title, sort_title, added_at, updated_at) VALUES (1, 'movie', 'a', 'Amber Road', 'Amber Road', 0, 0)`,
		`INSERT INTO items (library_id, kind, group_key, title, sort_title, added_at, updated_at) VALUES (1, 'movie', 'b', 'Birch Lane', 'Birch Lane', 0, 0)`,
		`INSERT INTO items (library_id, kind, group_key, title, sort_title, added_at, updated_at) VALUES (2, 'movie', 'c', 'Cold Spring', 'Cold Spring', 0, 0)`,
	} {
		if _, err := conn.Exec(q); err != nil {
			t.Fatal(err)
		}
	}
	var out bytes.Buffer
	if err := watchExport(ctx, conn, &out, "movies", 30); err != nil {
		t.Fatal(err)
	}
	lines := strings.Split(strings.TrimSpace(out.String()), "\n")
	if len(lines) != 2 {
		t.Fatalf("want 2 lines for Movies, got %q", out.String())
	}
	var row struct {
		Title        string
		LastPlayedAt *int64 `json:"last_played_at"`
	}
	if err := json.Unmarshal([]byte(lines[0]), &row); err != nil || row.Title != "Amber Road" || row.LastPlayedAt != nil {
		t.Fatalf("first line %q: %v", lines[0], err)
	}
	if err := watchExport(ctx, conn, &out, "Nope", 0); err == nil || !strings.Contains(err.Error(), "no library named") {
		t.Fatalf("unknown library: %v", err)
	}
}

// The nightly backup goes by the calendar, not by uptime: a server restarted
// several times a day (deploys) must not fill the week of nightlies with
// copies from one day, and one up for weeks still gets one a day.
func TestNightlyDueByDate(t *testing.T) {
	dir := t.TempDir()
	now := time.Date(2026, 11, 1, 5, 0, 0, 0, time.UTC)
	if !nightlyDue(dir, now) {
		t.Fatal("no backups yet: not due")
	}
	for _, n := range []string{"vcrx-nightly-20261031T230000Z.db", "vcrx-pre-migrate-v18-20261101T040000Z.db"} {
		if err := os.WriteFile(filepath.Join(dir, n), []byte("x"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	if !nightlyDue(dir, now) {
		t.Fatal("last nightly was yesterday (a pre-migrate copy from today does not count): not due")
	}
	if err := os.WriteFile(filepath.Join(dir, "vcrx-nightly-20261101T001000Z.db"), []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	if nightlyDue(dir, now) {
		t.Fatal("already one for today: due again")
	}
	if !nightlyDue(dir, now.Add(20*time.Hour)) {
		t.Fatal("next day: not due")
	}
}

// Taking it twice on one day, as a restart would, leaves one copy.
func TestNightlyBackupOncePerDay(t *testing.T) {
	dir := t.TempDir()
	conn, err := db.Open(filepath.Join(dir, "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	log := slog.New(slog.NewTextHandler(io.Discard, nil))
	ctx := context.Background()
	if _, err := db.Migrate(ctx, conn, "", log); err != nil {
		t.Fatal(err)
	}
	backups := filepath.Join(dir, "backups")
	nightly := &nightlyBackup{dir: backups}
	for i := 0; i < 2; i++ {
		if i > 0 {
			time.Sleep(1100 * time.Millisecond) // backup names carry the second
		}
		nightly.maybe(ctx, log, conn, time.Now())
	}
	got, _ := filepath.Glob(filepath.Join(backups, "vcrx-nightly-*.db"))
	if len(got) != 1 {
		t.Fatalf("nightlies after two runs on one day = %v, want 1", got)
	}
}

// What /readyz says about the backups: a new or just restarted server is fine,
// a missed day or a failed try is named, and the next good backup clears it.
func TestNightlyBackupState(t *testing.T) {
	dir := t.TempDir()
	conn, err := db.Open(filepath.Join(dir, "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	log := slog.New(slog.NewTextHandler(io.Discard, nil))
	ctx := context.Background()
	if _, err := db.Migrate(ctx, conn, "", log); err != nil {
		t.Fatal(err)
	}
	now := time.Now().UTC()
	backups := filepath.Join(dir, "backups")
	b := &nightlyBackup{dir: backups, started: now}
	want := func(step string, at time.Time, prefix string) {
		t.Helper()
		if got := b.state(at); !strings.HasPrefix(got, prefix) {
			t.Fatalf("%s: %q, want %q", step, got, prefix)
		}
	}
	want("new install", now.Add(9*time.Minute), "ok")
	want("an hour up and still none", now.Add(2*time.Hour), "overdue: there is no nightly backup")

	if err := os.Mkdir(backups, 0o700); err != nil {
		t.Fatal(err)
	}
	old := filepath.Join(backups, "vcrx-nightly-"+now.Add(-72*time.Hour).Format("20060102T150405Z")+".db")
	if err := os.WriteFile(old, []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	want("restarted after days off", now.Add(9*time.Minute), "ok")
	want("the old one was not replaced", now.Add(2*time.Hour), "overdue: the newest nightly backup is from ")

	// A file where the folder belongs makes the backup fail.
	b.dir = filepath.Join(dir, "blocked")
	if err := os.WriteFile(b.dir, []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	b.maybe(ctx, log, conn, now)
	want("failed try, at once", now.Add(time.Minute), "failed: ")

	b.dir = backups
	b.maybe(ctx, log, conn, now)
	want("next good backup", now.Add(2*time.Hour), "ok")
	want("a day later, not yet late", now.Add(25*time.Hour), "ok")
	want("a day missed", now.Add(27*time.Hour), "overdue: ")

	// The clock was wrong when a backup was taken, or is wrong now.
	b.started = now
	ahead := filepath.Join(backups, "vcrx-nightly-"+now.Add(72*time.Hour).Format("20060102T150405Z")+".db")
	if err := os.WriteFile(ahead, []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	want("dated days ahead, even just started", now.Add(time.Minute), "future: the newest nightly backup is dated ")
	want("within a day ahead", now.Add(49*time.Hour), "ok")
}

// A file that only looks like a nightly backup neither stands in for one nor
// stops the next one being taken.
func TestNightlyIgnoresStrayNames(t *testing.T) {
	dir := t.TempDir()
	now := time.Date(2026, 11, 1, 5, 0, 0, 0, time.UTC)
	b := &nightlyBackup{dir: dir, started: now.Add(-2 * time.Hour)}
	write := func(name string) {
		t.Helper()
		if err := os.WriteFile(filepath.Join(dir, name), []byte("x"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	write("vcrx-nightly-old.db")
	if !nightlyDue(dir, now) {
		t.Fatal("only a stray file: not due")
	}
	if got := b.state(now); got != "overdue: there is no nightly backup" {
		t.Fatalf("only a stray file: %q", got)
	}
	write("vcrx-nightly-20261101T001000Z.db")
	if nightlyDue(dir, now) {
		t.Fatal("today's backup beside a stray file: due again")
	}
	if got := b.state(now); got != "ok" {
		t.Fatalf("today's backup beside a stray file: %q", got)
	}
}

// A nightly pass keeps seven real backups however many other files sit beside
// them, and deletes none of those files.
func TestNightlyPassWithStrayFiles(t *testing.T) {
	dir := t.TempDir()
	conn, err := db.Open(filepath.Join(dir, "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	log := slog.New(slog.NewTextHandler(io.Discard, nil))
	ctx := context.Background()
	if _, err := db.Migrate(ctx, conn, "", log); err != nil {
		t.Fatal(err)
	}
	backups := filepath.Join(dir, "backups")
	if err := os.Mkdir(backups, 0o700); err != nil {
		t.Fatal(err)
	}
	write := func(name string) string {
		t.Helper()
		if err := os.WriteFile(filepath.Join(backups, name), []byte("x"), 0o600); err != nil {
			t.Fatal(err)
		}
		return name
	}
	now := time.Now().UTC()
	var old, strays []string // old is newest first
	for i := 1; i <= 7; i++ {
		old = append(old, write("vcrx-nightly-"+now.AddDate(0, 0, -i).Format("20060102T150405Z")+".db"))
	}
	for _, s := range []string{"old", "copy", "before-upgrade", "1", "2", "x", "20200101T000000Z-keep"} {
		strays = append(strays, write("vcrx-nightly-"+s+".db"))
	}

	(&nightlyBackup{dir: backups}).maybe(ctx, log, conn, now)

	for _, n := range append(strays, old[:6]...) {
		if _, err := os.Stat(filepath.Join(backups, n)); err != nil {
			t.Errorf("gone: %v", err)
		}
	}
	if _, err := os.Stat(filepath.Join(backups, old[6])); err == nil {
		t.Errorf("the oldest of eight was kept: %s", old[6])
	}
	// Six old ones, tonight's and the seven other files.
	if all, _ := filepath.Glob(filepath.Join(backups, "vcrx-nightly-*.db")); len(all) != 14 {
		t.Errorf("left %d files: %v", len(all), all)
	}
}

type fakeScans struct{ live bool }

func (f *fakeScans) Shutdown(ctx context.Context) error {
	f.live = ctx.Err() == nil
	return nil
}

// A stream never finishes by itself, so shutdown must not spend the whole
// budget waiting for it: after the request grace its context (which ffmpeg
// runs on) is cancelled, and the scans still get a deadline of their own.
func TestShutdownStopsStreamsAndLeavesTheScansTime(t *testing.T) {
	reqCtx, cancelRequests := context.WithCancel(context.Background())
	defer cancelRequests()
	started, stopped := make(chan struct{}), make(chan struct{})
	hs := &http.Server{
		Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			close(started)
			<-r.Context().Done() // a stream: runs until its client or the server ends it
			close(stopped)
		}),
		BaseContext: func(net.Listener) context.Context { return reqCtx },
	}
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	go func() { _ = hs.Serve(ln) }()
	go func() {
		if resp, err := http.Get("http://" + ln.Addr().String() + "/stream.mp4"); err == nil {
			_ = resp.Body.Close()
		}
	}()
	<-started
	scans := &fakeScans{}
	log := slog.New(slog.NewTextHandler(io.Discard, nil))
	begin := time.Now()
	if err := shutdown(log, hs, cancelRequests, scans, 200*time.Millisecond, time.Second); err != nil {
		t.Fatalf("shutdown: %v", err)
	}
	select {
	case <-stopped:
	case <-time.After(2 * time.Second):
		t.Fatal("the open stream's context was never cancelled")
	}
	if took := time.Since(begin); took > 2*time.Second {
		t.Errorf("shutdown took %s", took)
	}
	if !scans.live {
		t.Error("the scans were handed an expired context")
	}
}

// migrate-check, as deploy.sh runs it: copy the live database, migrate the
// copy, pass; and fail, leaving the live file alone, when the copy cannot be
// migrated (here a database newer than this binary, as a rollback would meet).
func TestMigrateCheckCommand(t *testing.T) {
	dir := t.TempDir()
	live := filepath.Join(dir, "live.db")
	conn, err := db.Open(live)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	if _, err := db.Migrate(context.Background(), conn, "", slog.New(slog.NewTextHandler(io.Discard, nil))); err != nil {
		t.Fatal(err)
	}
	if err := migrateCheck([]string{"-from", live, "-db", filepath.Join(dir, "a.db")}); err != nil {
		t.Fatalf("a current database failed the dry run: %v", err)
	}
	if _, err := conn.Exec(`INSERT INTO schema_migrations (version, name, applied_at) VALUES (9999, 'future.sql', 0)`); err != nil {
		t.Fatal(err)
	}
	err = migrateCheck([]string{"-from", live, "-db", filepath.Join(dir, "b.db")})
	if err == nil || !strings.Contains(err.Error(), "dry run failed") {
		t.Fatalf("err = %v, want the dry run to fail", err)
	}
	if err := migrateCheck(nil); err == nil || !strings.Contains(err.Error(), "usage") {
		t.Fatalf("no -db: err = %v", err)
	}
}

// Hardware conversion is off without a device. A device that does not work is
// logged once with the reason and leaves the server to start on the CPU, and
// one is not even tried when transcoding is off.
func TestProbeHardwareStatus(t *testing.T) {
	var out bytes.Buffer
	log := slog.New(slog.NewTextHandler(&out, nil))
	rmx := remux.New("ffmpeg-not-here", "ffprobe", 1, log)
	ctx := context.Background()
	if st := probeHardware(ctx, rmx, "", true, log); st != nil || out.Len() != 0 {
		t.Fatalf("no device: %+v %s", st, out.String())
	}
	device := filepath.Join(t.TempDir(), "renderD128")
	if err := os.WriteFile(device, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	if st := probeHardware(ctx, rmx, device, false, log); st == nil || st.Active || st.Reason != "video transcoding is off" {
		t.Fatalf("transcoding off: %+v", st)
	}
	out.Reset()
	st := probeHardware(ctx, rmx, device, true, log)
	if st == nil || st.Active || !strings.Contains(st.Reason, "test encode") {
		t.Fatalf("no ffmpeg: %+v", st)
	}
	if strings.Count(out.String(), "\n") != 1 || !strings.Contains(out.String(), "the graphics chip is not used") {
		t.Fatalf("log: %s", out.String())
	}
}
