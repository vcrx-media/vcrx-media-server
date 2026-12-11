//go:build unix

package db

import (
	"context"
	"fmt"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"testing"
	"time"
)

// A backup that fails while it writes (a full disk) must leave nothing
// behind: a partial copy holds the space that ran out, counts as the day's
// nightly backup so the day is never retried, and takes the place of a good
// copy when old ones are pruned. The disk filling is made real in a child
// process whose file size limit is lower than the database.
func TestBackupThatFailsWritingLeavesNoFile(t *testing.T) {
	if os.Getenv("VCRX_BACKUP_FILL_CHILD") == "1" {
		backupUnderSizeLimit(t)
		return
	}
	cmd := exec.Command(os.Args[0], "-test.run=^TestBackupThatFailsWritingLeavesNoFile$", "-test.count=1", "-test.v")
	cmd.Env = append(os.Environ(), "VCRX_BACKUP_FILL_CHILD=1")
	out, err := cmd.CombinedOutput()
	if err != nil {
		t.Fatalf("child failed: %v\n%s", err, out)
	}
	if strings.Contains(string(out), "cannot limit the file size here") {
		t.Skipf("this machine does not let a test lower its file size limit:\n%s", out)
	}
	if !strings.Contains(string(out), "backup failed as expected") {
		t.Fatalf("the child never reached the failing backup:\n%s", out)
	}
	if !strings.Contains(string(out), "nothing left behind") {
		t.Errorf("a failed backup left files behind:\n%s", out)
	}
}

// backupUnderSizeLimit runs in the child: it fills a database, lowers the
// file size limit below it, backs up, and reports what the backup left.
func backupUnderSizeLimit(t *testing.T) {
	ctx := context.Background()
	dir := t.TempDir()
	conn, err := Open(filepath.Join(dir, "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	if _, err := Migrate(ctx, conn, "", quiet()); err != nil {
		t.Fatal(err)
	}
	// About 4 MB of rows, well over the limit below.
	if _, err := conn.Exec(`CREATE TABLE filler (b BLOB)`); err != nil {
		t.Fatal(err)
	}
	if _, err := conn.Exec(`WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 1000)
		INSERT INTO filler SELECT randomblob(4096) FROM n`); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(filepath.Join(dir, "backups"), 0o750); err != nil {
		t.Fatal(err)
	}
	// Past the limit a write fails with EFBIG instead of the process
	// being killed, as ENOSPC would fail it on a full disk.
	signal.Ignore(syscall.SIGXFSZ)
	lim := syscall.Rlimit{Cur: 1 << 20, Max: 1 << 20}
	if err := syscall.Setrlimit(syscall.RLIMIT_FSIZE, &lim); err != nil {
		t.Skipf("cannot limit the file size here: %v", err)
	}
	if _, err := Backup(ctx, conn, filepath.Join(dir, "backups"), "nightly"); err == nil {
		t.Fatal("the backup succeeded under a 1 MB file size limit")
	}
	t.Log("backup failed as expected")
	// Nothing left means the day is not marked done, so it is retried.
	if left, _ := filepath.Glob(filepath.Join(dir, "backups", "*")); len(left) == 0 {
		t.Log("nothing left behind")
	} else {
		t.Logf("left behind: %v", left)
	}
}

// Two backups with one tag in one second get one name. The second must fail
// without touching the first, which may be the only good copy.
func TestBackupNeverRemovesACopyAlreadyThere(t *testing.T) {
	dir := t.TempDir()
	conn, err := Open(filepath.Join(dir, "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	if _, err := Migrate(context.Background(), conn, "", quiet()); err != nil {
		t.Fatal(err)
	}
	defer func(f func() time.Time) { backupClock = f }(backupClock)
	at := time.Date(2026, 12, 10, 4, 0, 0, 0, time.UTC)
	backupClock = func() time.Time { return at }
	backups := filepath.Join(dir, "backups")
	first, err := Backup(context.Background(), conn, backups, "nightly")
	if err != nil {
		t.Fatal(err)
	}
	before, _ := os.ReadFile(first)
	if _, err := Backup(context.Background(), conn, backups, "nightly"); err == nil {
		t.Fatal("a second backup under the same name succeeded")
	}
	after, err := os.ReadFile(first)
	if err != nil || len(after) == 0 || string(after) != string(before) {
		t.Errorf("the first backup was touched: %d bytes before, %d after, %v", len(before), len(after), err)
	}
}

// Two backups with one tag in one second, at once (vcrx migrate run while
// the server starts): whichever reports success must have its copy kept
// whole; the other fails and removes only its own.
func TestConcurrentBackupsNeverRemoveEachOthersCopy(t *testing.T) {
	dir := t.TempDir()
	conn, err := Open(filepath.Join(dir, "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	if _, err := Migrate(context.Background(), conn, "", quiet()); err != nil {
		t.Fatal(err)
	}
	defer func(f func() time.Time) { backupClock = f }(backupClock)
	at := time.Date(2026, 12, 10, 4, 0, 0, 0, time.UTC)
	backupClock = func() time.Time { return at }
	for i := range 20 {
		backups := filepath.Join(dir, fmt.Sprintf("round-%d", i))
		var wg sync.WaitGroup
		paths := make([]string, 2)
		errs := make([]error, 2)
		for g := range 2 {
			wg.Add(1)
			go func() {
				defer wg.Done()
				paths[g], errs[g] = Backup(context.Background(), conn, backups, "pre-migrate-v1")
			}()
		}
		wg.Wait()
		ok := 0
		for g := range 2 {
			if errs[g] != nil {
				continue
			}
			ok++
			if err := integrityCheck(context.Background(), paths[g]); err != nil {
				t.Fatalf("round %d: success returned for %s, but the copy is gone or damaged: %v", i, paths[g], err)
			}
		}
		if ok != 1 {
			t.Fatalf("round %d: %d of 2 backups under one name succeeded (%v), want exactly 1", i, ok, errs)
		}
		if left, _ := filepath.Glob(filepath.Join(backups, ".vcrx-*")); len(left) != 0 {
			t.Fatalf("round %d: partial copies left: %v", i, left)
		}
	}
}

// A process killed while backing up leaves its partial copy. It never looks
// like a backup, and a later backup removes it once it is old enough to be
// a dead process's, not one still writing.
func TestPartialCopiesNeverPassForBackups(t *testing.T) {
	dir := t.TempDir()
	conn, err := Open(filepath.Join(dir, "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	if _, err := Migrate(context.Background(), conn, "", quiet()); err != nil {
		t.Fatal(err)
	}
	backups := filepath.Join(dir, "backups")
	if err := os.MkdirAll(backups, 0o750); err != nil {
		t.Fatal(err)
	}
	old := filepath.Join(backups, ".vcrx-nightly-111"+partialSuffix)
	fresh := filepath.Join(backups, ".vcrx-nightly-222"+partialSuffix)
	for _, p := range []string{old, old + "-journal", fresh} {
		if err := os.WriteFile(p, []byte("half a copy"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	long := time.Now().Add(-2 * partialAge)
	for _, p := range []string{old, old + "-journal"} {
		if err := os.Chtimes(p, long, long); err != nil {
			t.Fatal(err)
		}
	}
	// What the nightly schedule and pruning look for.
	if m, _ := filepath.Glob(filepath.Join(backups, "vcrx-nightly-*.db")); len(m) != 0 {
		t.Fatalf("a partial copy matches the nightly backups: %v", m)
	}
	if _, err := Backup(context.Background(), conn, backups, "nightly"); err != nil {
		t.Fatal(err)
	}
	for _, p := range []string{old, old + "-journal"} {
		if _, err := os.Stat(p); err == nil {
			t.Errorf("an old partial copy was not removed: %s", filepath.Base(p))
		}
	}
	if _, err := os.Stat(fresh); err != nil {
		t.Errorf("a fresh partial copy, maybe still being written, was removed: %v", err)
	}
}

// A filesystem without hard links still keeps backups, and still never
// replaces one already under the name.
func TestBackupWithoutHardLinks(t *testing.T) {
	dir := t.TempDir()
	conn, err := Open(filepath.Join(dir, "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	if _, err := Migrate(context.Background(), conn, "", quiet()); err != nil {
		t.Fatal(err)
	}
	defer func(f func(string, string) error) { linkFile = f }(linkFile)
	linkFile = func(string, string) error { return &os.LinkError{Op: "link", Err: syscall.EPERM} }
	defer func(f func() time.Time) { backupClock = f }(backupClock)
	at := time.Date(2026, 12, 10, 4, 0, 0, 0, time.UTC)
	backupClock = func() time.Time { return at }
	backups := filepath.Join(dir, "backups")
	first, err := Backup(context.Background(), conn, backups, "nightly")
	if err != nil {
		t.Fatalf("no hard links: %v", err)
	}
	if err := integrityCheck(context.Background(), first); err != nil {
		t.Fatal(err)
	}
	before, _ := os.ReadFile(first)
	if _, err := Backup(context.Background(), conn, backups, "nightly"); err == nil {
		t.Fatal("no hard links: a second backup under the same name succeeded")
	}
	if after, _ := os.ReadFile(first); string(after) != string(before) {
		t.Error("no hard links: the first backup was replaced")
	}
	if left, _ := filepath.Glob(filepath.Join(backups, ".vcrx-*")); len(left) != 0 {
		t.Errorf("partial copies left: %v", left)
	}
}

// A backup folder whose name holds glob characters is swept as it is named.
func TestSweepReadsTheFolderLiterally(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "config[1]")
	if err := os.MkdirAll(dir, 0o750); err != nil {
		t.Fatal(err)
	}
	old := filepath.Join(dir, ".vcrx-nightly-111"+partialSuffix)
	if err := os.WriteFile(old, []byte("half"), 0o600); err != nil {
		t.Fatal(err)
	}
	long := time.Now().Add(-2 * partialAge)
	if err := os.Chtimes(old, long, long); err != nil {
		t.Fatal(err)
	}
	sweepPartials(dir)
	if _, err := os.Stat(old); err == nil {
		t.Error("an old partial copy in config[1] was not removed")
	}
}
