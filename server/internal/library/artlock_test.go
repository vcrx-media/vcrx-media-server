package library

import (
	"database/sql"
	"io/fs"
	"os"
	"strings"
	"syscall"
	"testing"
)

// A stat of artwork on a slow share must not happen while the scanner holds
// SQLite's write lock, or every other writer waits on the share.
func TestArtworkIsNotStattedInsideTheWriteTransaction(t *testing.T) {
	const a, b = "A/Paper Lantern (2001)/", "B/Paper Lantern (2001)/"
	e := newEnv(t, KindMovie, "title_year", map[string]string{
		a + "Paper Lantern (2001) - 1080p.mkv": "one",
		a + "poster.jpg":                       "jpg",
	})
	e.scan(Options{})

	var file string
	if err := e.db.QueryRow(`SELECT file FROM pragma_database_list WHERE name = 'main'`).Scan(&file); err != nil {
		t.Fatal(err)
	}
	// Another writer that does not wait.
	other, err := sql.Open("sqlite", "file:"+file+"?_pragma=busy_timeout(0)&_txlock=immediate")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = other.Close() }()

	stats, locked := 0, 0
	statFile = func(p string) (fs.FileInfo, error) {
		if strings.HasSuffix(p, "poster.jpg") {
			stats++
			if tx, err := other.Begin(); err != nil {
				locked++
			} else {
				_ = tx.Rollback()
			}
		}
		return os.Stat(p)
	}
	t.Cleanup(func() { statFile = os.Stat })

	// A second copy in another folder, with a poster of its own: the item
	// keeps the first while that file exists.
	e.write(map[string]string{
		b + "Paper Lantern (2001) - 2160p.mkv": "two",
		b + "poster.jpg":                       "jpg",
	})
	e.scan(Options{})
	if stats == 0 {
		t.Fatal("the scan never statted the recorded poster")
	}
	if locked != 0 {
		t.Errorf("%d of %d poster stats ran with the database locked for writing", locked, stats)
	}
	if got := e.str(`SELECT source_path FROM artwork WHERE kind = 'poster'`); got != e.path(a+"poster.jpg") {
		t.Errorf("poster = %s, want the first folder's", got)
	}
}

// The recorded artwork is replaced by what was found when it cannot be statted,
// and kept while it can.
func TestAnotherFoldersArtworkReplacesAnUnreadableOne(t *testing.T) {
	const a, b = "A/Paper Lantern (1931)/", "B/Paper Lantern (1931)/"
	e := newEnv(t, KindMovie, "title_year", map[string]string{
		a + "Paper Lantern (1931) - 1080p.mkv": "one",
		a + "poster.jpg":                       "jpg",
	})
	e.scan(Options{})
	statFile = func(p string) (fs.FileInfo, error) {
		if p == e.path(a+"poster.jpg") {
			return nil, &fs.PathError{Op: "stat", Path: p, Err: syscall.EIO}
		}
		return os.Stat(p)
	}
	t.Cleanup(func() { statFile = os.Stat })
	e.write(map[string]string{
		b + "Paper Lantern (1931) - 2160p.mkv": "two",
		b + "poster.jpg":                       "jpg",
	})
	e.scan(Options{})
	if got := e.str(`SELECT source_path FROM artwork WHERE kind = 'poster'`); got != e.path(b+"poster.jpg") {
		t.Errorf("poster = %s, want the readable one", got)
	}
}
