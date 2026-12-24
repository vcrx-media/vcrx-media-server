package admin

import (
	"context"
	"errors"
	"io"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/pete-builds/vcrx-media-server/server/internal/config"
	"github.com/pete-builds/vcrx-media-server/server/internal/library"
	"github.com/pete-builds/vcrx-media-server/server/internal/probe"
)

type noProbe struct{}

func (noProbe) Probe(context.Context, string) (*probe.Result, error) { return &probe.Result{}, nil }

// renameFixture is a server with a TV library declared in vcrx.yaml, one
// episode scanned into it, watched by a friend who is granted it.
func renameFixture(t *testing.T) (*Admin, []config.LibrarySpec, int64) {
	t.Helper()
	media := t.TempDir()
	season := filepath.Join(media, "TV", "Some Show", "Season 01")
	if err := os.MkdirAll(season, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(season, "Some Show - S01E01.mkv"), []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	a := folderAdmin(t, media)
	specs := []config.LibrarySpec{{Name: "TV", Kind: "show", Path: filepath.Join(media, "TV")}}
	restart(t, a, specs)
	libs := list(t, a)
	if len(libs) != 1 {
		t.Fatalf("libraries = %+v", libs)
	}
	id := libs[0].ID
	scan(t, a, id)
	for _, q := range []string{
		`INSERT INTO users (id, username, password_hash, created_at, updated_at) VALUES (7, 'friend', 'x', 1, 1)`,
		`INSERT INTO library_grants (user_id, library_id) SELECT 7, id FROM libraries`,
		`INSERT INTO dlna_libraries (library_id, shared_at) SELECT id, 1 FROM libraries`,
		`INSERT INTO watch_state (user_id, item_id, position_ms, duration_ms, last_played_at, updated_at)
			SELECT 7, id, 4200, 9000, 1, 1 FROM items WHERE kind = 'episode'`,
	} {
		if _, err := a.DB.Exec(q); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
	}
	return a, specs, id
}

func restart(t *testing.T, a *Admin, specs []config.LibrarySpec) {
	t.Helper()
	if err := a.SyncConfigLibraries(context.Background(), specs); err != nil {
		t.Fatal(err)
	}
}

func scan(t *testing.T, a *Admin, id int64) {
	t.Helper()
	log := slog.New(slog.NewTextHandler(io.Discard, nil))
	s := &library.Scanner{DB: a.DB, Prober: noProbe{}, Log: log, ProbeConcurrency: 1, LockDir: t.TempDir()}
	if _, err := library.NewManager(s, log).RunNow(context.Background(), id, library.Options{Trigger: "cli"}); err != nil {
		t.Fatal(err)
	}
}

func list(t *testing.T, a *Admin) []Library {
	t.Helper()
	libs, err := a.Libraries(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	return libs
}

func rename(t *testing.T, a *Admin, id int64, name string) {
	t.Helper()
	if _, _, err := a.RenameLibrary(context.Background(), id, name); err != nil {
		t.Fatal(err)
	}
}

// intact is one library with this id and name, still holding its episode, the
// friend's place in it, the grant and the DLNA share.
func intact(t *testing.T, a *Admin, id int64, name string) {
	t.Helper()
	libs := list(t, a)
	if len(libs) != 1 || libs[0].ID != id || libs[0].Name != name || libs[0].ItemCount != 1 {
		t.Fatalf("libraries = %+v, want only %d %q with one show", libs, id, name)
	}
	var n int
	if err := a.DB.QueryRow(`SELECT COUNT(*) FROM watch_state w JOIN items i ON i.id = w.item_id
		JOIN library_grants g ON g.library_id = i.library_id AND g.user_id = w.user_id
		JOIN dlna_libraries d ON d.library_id = i.library_id
		WHERE i.library_id = ? AND i.missing_since IS NULL AND w.position_ms = 4200`, id).Scan(&n); err != nil || n != 1 {
		t.Fatalf("watch history with its grant and share = %d, %v; want 1", n, err)
	}
}

func TestRenameThenRestartAndScan(t *testing.T) {
	a, specs, id := renameFixture(t)
	rename(t, a, id, "  TV Shows ")
	intact(t, a, id, "TV Shows")
	restart(t, a, specs)
	restart(t, a, specs)
	intact(t, a, id, "TV Shows")
	scan(t, a, id)
	intact(t, a, id, "TV Shows")

	rename(t, a, id, "TV")
	restart(t, a, specs)
	intact(t, a, id, "TV")
}

// Editing vcrx.yaml to the new name too means the same library, and it then
// survives another rename under that newer name.
func TestRenameThenEditConfigToNewName(t *testing.T) {
	a, specs, id := renameFixture(t)
	rename(t, a, id, "TV Shows")
	specs[0].Name = "tv shows"
	restart(t, a, specs)
	intact(t, a, id, "TV Shows")
	rename(t, a, id, "Series")
	restart(t, a, specs)
	intact(t, a, id, "Series")
}

// The link is recorded even by a start that cannot apply the entry.
func TestRenameAfterStartWithoutTheFolder(t *testing.T) {
	a, specs, id := renameFixture(t)
	// As a database from before config names, started with the share away.
	if _, err := a.DB.Exec(`UPDATE libraries SET config_name = NULL`); err != nil {
		t.Fatal(err)
	}
	gone := []config.LibrarySpec{specs[0]}
	gone[0].Path += "-unmounted"
	if err := a.SyncConfigLibraries(context.Background(), gone); err == nil {
		t.Fatal("want the folder refused")
	}
	rename(t, a, id, "TV Shows")
	restart(t, a, specs)
	intact(t, a, id, "TV Shows")
}

func TestRenameWithNewAndRemovedConfigEntries(t *testing.T) {
	a, specs, id := renameFixture(t)
	rename(t, a, id, "TV Shows")
	extra := config.LibrarySpec{Name: "Films", Kind: "movie", Path: filepath.Join(a.MediaRoots[0], "TV")}
	restart(t, a, append(specs, extra))
	if libs := list(t, a); len(libs) != 2 || libs[0].Name != "Films" || libs[1].ID != id {
		t.Fatalf("after a new entry = %+v", libs)
	}
	// Removing an entry deletes nothing, and putting it back adds nothing.
	restart(t, a, nil)
	restart(t, a, specs)
	if libs := list(t, a); len(libs) != 2 || libs[1].ID != id || libs[1].Name != "TV Shows" {
		t.Fatalf("after removing and restoring = %+v", libs)
	}
}

// An entry under the new name beside the one under the old name is a second
// library nobody can have; it is reported and the first is left as it was,
// whichever comes first in the file.
func TestConfigListsOldAndNewName(t *testing.T) {
	a, specs, id := renameFixture(t)
	rename(t, a, id, "TV Shows")
	other := specs[0]
	other.Name, other.Path = "TV Shows", a.MediaRoots[0]
	for _, both := range [][]config.LibrarySpec{{specs[0], other}, {other, specs[0]}} {
		err := a.SyncConfigLibraries(context.Background(), both)
		if err == nil || !strings.Contains(err.Error(), `calls "TV"`) {
			t.Fatalf("err = %v, want both names reported", err)
		}
		intact(t, a, id, "TV Shows")
		if got := list(t, a)[0].RootPath; got != specs[0].Path {
			t.Fatalf("root = %s, want %s", got, specs[0].Path)
		}
	}
}

func TestRenameRefused(t *testing.T) {
	a, specs, id := renameFixture(t)
	ctx := context.Background()
	films, err := a.CreateLibrary(ctx, LibraryInput{Name: "Films", Kind: "movie", RootPath: a.MediaRoots[0]})
	if err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"Films", "fILMS", " films "} {
		if _, _, err := a.RenameLibrary(ctx, id, name); !errors.Is(err, ErrConflict) || !strings.Contains(err.Error(), `"Films" already exists`) {
			t.Errorf("rename to %q = %v", name, err)
		}
	}
	// Rename and create share one rule.
	for _, name := range []string{"", "   ", strings.Repeat("\u00e9", 101), "TV\nShows", "TV\x00", "TV\tShows", "TV\u0085Shows",
		"TV\u2028Shows", "TV\u2029Shows", "TV\u202eShows", "TV\u2067Shows", "TV\u200fShows", "TV\u200bShows", "\ufeffTV", "\u200b",
		"\u3164", "\u2800 \u2800", "\u0301", "\u200c", "\u200d \u200c\u200d", "TV\xffShows"} {
		if _, _, err := a.RenameLibrary(ctx, id, name); err == nil || errors.Is(err, ErrConflict) {
			t.Errorf("rename to %q = %v, want refused", name, err)
		}
		if _, err := a.CreateLibrary(ctx, LibraryInput{Name: name, Kind: "show", RootPath: a.MediaRoots[0]}); err == nil || errors.Is(err, ErrConflict) {
			t.Errorf("create as %q = %v, want refused", name, err)
		}
	}
	// The joiners spell words and emoji: a Persian word, a Hindi pair that
	// differs only by one, and the family.
	for _, name := range []string{"\u0645\u06cc\u200c\u0634\u0648\u062f", "\u0915\u094d\u200d\u0937 \u0915\u094d\u200c\u0937",
		"\U0001F468\u200d\U0001F469\u200d\U0001F467"} {
		l, err := a.CreateLibrary(ctx, LibraryInput{Name: name, Kind: "show", RootPath: a.MediaRoots[0]})
		if err != nil || l.Name != name {
			t.Errorf("create as %q = %q, %v", name, l.Name, err)
			continue
		}
		if _, err := a.DB.Exec(`DELETE FROM libraries WHERE id = ?`, l.ID); err != nil {
			t.Fatal(err)
		}
		if _, got, err := a.RenameLibrary(ctx, films.ID, name); err != nil || got.Name != name {
			t.Errorf("rename to %q = %q, %v", name, got.Name, err)
		}
		rename(t, a, films.ID, "Films")
	}
	if _, _, err := a.RenameLibrary(ctx, 999, "Other"); !errors.Is(err, ErrNotFound) {
		t.Errorf("unknown library = %v", err)
	}
	if got := list(t, a); got[1].Name != "TV" || got[0].Name != "Films" {
		t.Errorf("a refused rename changed something: %+v", got)
	}

	// The name vcrx.yaml knows a renamed library by is still taken.
	rename(t, a, id, "TV Shows")
	_, _, err = a.RenameLibrary(ctx, films.ID, "tv")
	if !errors.Is(err, ErrConflict) || !strings.Contains(err.Error(), `The name "TV" is kept for the library "TV Shows"`) {
		t.Errorf("rename to another's config name = %v", err)
	}
	if _, err := a.CreateLibrary(ctx, LibraryInput{Name: "tv", Kind: "show", RootPath: a.MediaRoots[0]}); !errors.Is(err, ErrConflict) {
		t.Errorf("create under another's config name = %v", err)
	}
	// Its own names are free to it, in any case.
	rename(t, a, id, "tv shows")
	rename(t, a, id, "Tv")
	restart(t, a, specs)
	// The limit counts characters, not bytes.
	rename(t, a, id, strings.Repeat("\u00e9", 100))
}

// A library stored under a name that would be refused today still loads, and
// its vcrx.yaml entry is still applied and recorded.
func TestExistingNameIsNotRechecked(t *testing.T) {
	a, specs, id := renameFixture(t)
	for _, name := range []string{"TV\u200bShows", "TV\tShows", strings.Repeat("a", 101), "\u200b"} {
		if _, err := a.DB.Exec(`UPDATE libraries SET name = ?, config_name = NULL`, name); err != nil {
			t.Fatal(err)
		}
		specs[0].Name, specs[0].ScanIntervalMinutes = name, 90
		restart(t, a, specs)
		intact(t, a, id, name)
		if l := list(t, a)[0]; l.ConfigName != name || l.ScanIntervalMinutes != 90 {
			t.Fatalf("after a start = %+v", l)
		}
		specs[0].ScanIntervalMinutes = 60
	}
}

// A library vcrx.yaml never declared has no link to it, so an entry added
// later under its old name is a new library, not a new folder for this one.
func TestRenameUndeclaredLibrary(t *testing.T) {
	a := folderAdmin(t, t.TempDir())
	ctx := context.Background()
	l, err := a.CreateLibrary(ctx, LibraryInput{Name: "Kids", Kind: "movie", RootPath: a.MediaRoots[0]})
	if err != nil {
		t.Fatal(err)
	}
	rename(t, a, l.ID, "Cartoons")
	restart(t, a, []config.LibrarySpec{{Name: "Kids", Kind: "movie", Path: a.MediaRoots[0]}})
	if libs := list(t, a); len(libs) != 2 || libs[0].Name != "Cartoons" || libs[1].Name != "Kids" {
		t.Fatalf("libraries = %+v", libs)
	}
}
