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

// A show and its season keep the posters of the first folder while those files
// exist, when the only episode left to read is in a second folder with its own.
func TestShowAndSeasonPostersStayWithTheFirstFolder(t *testing.T) {
	const a, b = "A/Quiet Street (2001)/", "B/Quiet Street (2001)/"
	const s = "Season 01/"
	e := newEnv(t, KindShow, "title_year", map[string]string{
		a + s + "Quiet Street - S01E01.mkv": "one",
		a + "poster.jpg":                    "jpg",
		a + s + "poster.jpg":                "jpg",
	})
	e.scan(Options{})
	// A scan takes a show's own art from the first of its folders it reads, so
	// the first folder keeps its posters and loses its episode.
	e.remove(a + s + "Quiet Street - S01E01.mkv")
	e.write(map[string]string{
		b + s + "Quiet Street - S01E02.mkv": "two",
		b + "poster.jpg":                    "jpg",
		b + s + "poster.jpg":                "jpg",
	})
	// Forced: half of the indexed episodes are gone, which stops a plain scan.
	e.scan(Options{Force: true})
	if n := e.count(`SELECT COUNT(*) FROM items WHERE kind IN ('show', 'season')`); n != 2 {
		t.Fatalf("%d shows and seasons, want the two folders joined into one of each", n)
	}
	for kind, want := range map[string]string{"show": e.path(a + "poster.jpg"), "season": e.path(a + s + "poster.jpg")} {
		if got := e.str(`SELECT w.source_path FROM artwork w JOIN items i ON i.id = w.item_id WHERE i.kind = ? AND w.kind = 'poster'`, kind); got != want {
			t.Errorf("%s poster = %s, want %s", kind, got, want)
		}
	}
}

// A folder where the recorded artwork was is not the artwork.
func TestADirectoryIsNotArtworkThatIsThere(t *testing.T) {
	there, gone := artStat(t.TempDir())
	if there || !gone {
		t.Errorf("a directory: there %v, gone %v; want false, true", there, gone)
	}
}
