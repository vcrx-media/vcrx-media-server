package library

import (
	"os"
	"strings"
	"testing"
	"time"
)

// A scan that could not read folders says so in its failed count, which
// Settings shows, not only in a warning nobody sees: those folders' files are
// hidden from every later scan until they read again.
func TestUnreadableFoldersCountAsFailed(t *testing.T) {
	if os.Geteuid() == 0 {
		t.Skip("running as root: permissions are not enforced")
	}
	e := newEnv(t, KindMovie, "folder", map[string]string{
		"A (2001)/A (2001).mkv": "a", "B (2002)/B (2002).mkv": "b", "C (2003)/C (2003).mkv": "c",
		"D (2004)/D (2004).mkv": "d", "E (2005)/E (2005).mkv": "e",
	})
	e.scan(Options{Trigger: "manual"})
	for _, d := range []string{"B (2002)", "C (2003)"} {
		if err := os.Chmod(e.path(d), 0o000); err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = os.Chmod(e.path(d), 0o755) })
	}
	run, err := e.scanErr(Options{Trigger: "manual"})
	if err != nil {
		t.Fatal(err)
	}
	if run.Failed != 2 || run.Missing != 0 || !strings.Contains(run.Error, "could not be read") {
		t.Errorf("two unreadable folders: failed %d, missing %d, error %q; want 2 failed, 0 missing, and the warning", run.Failed, run.Missing, run.Error)
	}
	var stored int
	if stored = e.count(`SELECT files_failed FROM scan_runs WHERE id = ?`, run.ID); stored != 2 {
		t.Errorf("scan_runs.files_failed = %d, want 2", stored)
	}
}

// Titles missing for MissingRetention are removed, with their watch state.
// The run says so: what it removed, by title.
func TestPurgeSaysWhatItRemoved(t *testing.T) {
	e := newEnv(t, KindMovie, "folder", map[string]string{
		"A (2001)/A (2001).mkv": "a", "B (2002)/B (2002).mkv": "b", "C (2003)/C (2003).mkv": "c",
	})
	e.scan(Options{Trigger: "manual"})
	e.remove("B (2002)/B (2002).mkv")
	e.scan(Options{Trigger: "manual"})
	e.clock.advance(MissingRetention + 24*time.Hour)
	run := e.scan(Options{Trigger: "schedule"})
	if run.Status != StatusOK || !strings.Contains(run.Error, "removed 1 file missing") || !strings.Contains(run.Error, "(first: B)") {
		t.Errorf("purge run: status %q, error %q; want ok and a note naming the removed title", run.Status, run.Error)
	}
	if n := e.count(`SELECT COUNT(*) FROM items`); n != 2 {
		t.Errorf("items left = %d, want 2", n)
	}
}

// A file that comes back after MissingRetention (a share offline for a month)
// is found again, not deleted on the scan that sees it.
func TestFileBackAfterRetentionIsKept(t *testing.T) {
	e := newEnv(t, KindMovie, "folder", map[string]string{
		"A (2001)/A (2001).mkv": "a", "B (2002)/B (2002).mkv": "b", "C (2003)/C (2003).mkv": "c",
	})
	e.scan(Options{Trigger: "manual"})
	item := e.id(`SELECT id FROM items WHERE title = 'B'`)
	e.remove("B (2002)/B (2002).mkv")
	e.scan(Options{Trigger: "manual"})
	e.clock.advance(MissingRetention + 24*time.Hour)
	e.write(map[string]string{"B (2002)/B (2002).mkv": "b"})
	e.scan(Options{Trigger: "schedule"})
	if n := e.count(`SELECT COUNT(*) FROM items WHERE id = ? AND missing_since IS NULL`, item); n != 1 {
		t.Errorf("a file back after %s: its item is gone or still missing (found %d), want the same item back", MissingRetention, n)
	}
}
