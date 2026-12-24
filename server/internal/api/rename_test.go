package api

import (
	"bytes"
	"fmt"
	"log/slog"
	"strings"
	"testing"
)

func TestAdminRenameLibrary(t *testing.T) {
	f := newFixture(t)
	var tv, movies int64
	for name, id := range map[string]*int64{"TV": &tv, "Movies": &movies} {
		if err := f.db.QueryRow(`SELECT id FROM libraries WHERE name = ?`, name).Scan(id); err != nil {
			t.Fatal(err)
		}
	}
	var logged bytes.Buffer
	f.srv.Log = slog.New(slog.NewTextHandler(&logged, nil))
	path := fmt.Sprintf("/api/v1/admin/libraries/%d/name", tv)
	put := func(path, name string) resp { return f.do("PUT", path, f.adminTok, map[string]any{"name": name}) }
	for _, c := range []struct {
		path, name string
		code       int
		says       string
	}{
		{path, "mOVIES", 409, `A library named \"Movies\" already exists.`},
		{path, "  ", 400, "1 to 100"},
		{path, strings.Repeat("a", 101), 400, "1 to 100"},
		{path, "TV\nShows", 400, "control characters"},
		{"/api/v1/admin/libraries/999/name", "Other", 404, "not_found"},
		{path, "TV Shows", 200, `"name":"TV Shows"`},
	} {
		if r := put(c.path, c.name); r.code != c.code || !strings.Contains(string(r.body), c.says) {
			t.Errorf("rename to %q = %d %s, want %d %s", c.name, r.code, r.body, c.code, c.says)
		}
	}
	// The only record of a rename: who, which library, and both names. A
	// refused one writes nothing.
	want := fmt.Sprintf(`msg="library renamed" library_id=%d from=TV to="TV Shows" by=pete`, tv)
	if got := logged.String(); strings.Count(got, "library renamed") != 1 || !strings.Contains(got, want) {
		t.Errorf("log = %s, want %s", got, want)
	}
	// Every client lists libraries from here.
	if r := f.do("GET", "/api/v1/libraries", f.adminTok, nil); !strings.Contains(string(r.body), fmt.Sprintf(`"id":%d,"name":"TV Shows"`, tv)) {
		t.Errorf("libraries = %s", r.body)
	}
	if r := f.do("PUT", path, f.friendTok, map[string]any{"name": "Mine"}); r.code != 403 {
		t.Errorf("a friend renaming = %d, want 403", r.code)
	}
}
