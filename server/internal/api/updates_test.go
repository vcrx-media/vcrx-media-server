package api

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/pete-builds/vcrx-media-server/server/internal/updates"
)

// withUpdates gives the fixture an update service with checks off and a TV
// app in the admin's folder. Nothing here can reach the internet: Run is
// never started.
func withUpdates(t *testing.T, f *fixture) (body []byte, sum string) {
	t.Helper()
	dir := t.TempDir()
	folder := filepath.Join(dir, "updates")
	if err := os.Mkdir(folder, 0o755); err != nil {
		t.Fatal(err)
	}
	body = content(5000)
	h := sha256.Sum256(body)
	sum = hex.EncodeToString(h[:])
	for name, b := range map[string][]byte{"vcrx-tv-v9.1.0.apk": body, "SHA256SUMS.txt": []byte(sum + "  vcrx-tv-v9.1.0.apk\n")} {
		if err := os.WriteFile(filepath.Join(folder, name), b, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	u, err := updates.New(context.Background(), updates.Options{DB: f.db, Log: f.srv.Log, Version: "v9.0.0", Install: "docker", Folder: folder, CacheDir: filepath.Join(dir, "cache")})
	if err != nil {
		t.Fatal(err)
	}
	f.srv.Updates = u
	return body, sum
}

func TestAppUpdate(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	f.srv.Version = "v9.0.0"
	if r := f.do("GET", "/api/v1/app-update?platform=tv", f.friendTok, nil); r.code != http.StatusNotFound {
		t.Fatalf("no update service: %d", r.code)
	}
	body, sum := withUpdates(t, f)
	device := f.invite(map[string]any{}).token
	peer := f.linkServer(nil).token
	file := "/api/v1/app-update/file?platform=tv&sha256=" + sum
	for who, tok := range map[string]string{"admin": f.adminTok, "friend": f.friendTok, "invited device": device} {
		r := f.do("GET", "/api/v1/app-update?platform=tv", tok, nil)
		var out struct {
			ServerVersion string `json:"server_version"`
			APIVersion    int    `json:"api_version"`
			ChecksOn      bool   `json:"checks_on"`
			App           *struct {
				Version, SHA256, Notes, URL string
				Size                        int
			}
		}
		r.json(t, &out)
		if r.code != 200 || out.ServerVersion != "v9.0.0" || out.APIVersion != 1 || out.ChecksOn || out.App == nil || out.App.Version != "9.1.0" ||
			out.App.SHA256 != sum || out.App.Size != len(body) || out.App.URL != file {
			t.Fatalf("%s: %d %s", who, r.code, r.body)
		}
		r = f.do("GET", out.App.URL, tok, nil)
		if r.code != 200 || string(r.body) != string(body) || r.hdr.Get("Content-Type") != "application/vnd.android.package-archive" ||
			!strings.Contains(r.hdr.Get("Content-Disposition"), "vcrx-tv-v9.1.0.apk") {
			t.Fatalf("%s downloads: %d %v", who, r.code, r.hdr)
		}
	}
	for who, c := range map[string]struct {
		tok  string
		want int
	}{"nobody": {"", 401}, "a linked server": {peer, 403}} {
		for _, u := range []string{"/api/v1/app-update?platform=tv", file} {
			if r := f.do("GET", u, c.tok, nil); r.code != c.want {
				t.Errorf("%s, %s: %d, want %d", who, u, r.code, c.want)
			}
		}
	}
	if r := f.do("GET", file, f.friendTok, nil, "Range", "bytes=4000-", "If-Range", `"`+sum+`"`); r.code != 206 || string(r.body) != string(body[4000:]) {
		t.Errorf("the rest of a download: %d, %d bytes", r.code, len(r.body))
	}
	if r := f.do("GET", "/api/v1/app-update?platform=phone", f.friendTok, nil); r.code != 200 || !strings.Contains(string(r.body), `"app":null`) {
		t.Errorf("nothing for the phone: %d %s", r.code, r.body)
	}
	for u, want := range map[string]int{
		"/api/v1/app-update":                                                          400,
		"/api/v1/app-update?platform=../tv":                                           400,
		"/api/v1/app-update/file?sha256=" + sum:                                       400,
		"/api/v1/app-update/file?platform=tv":                                         404,
		"/api/v1/app-update/file?platform=phone&sha256=" + sum:                        404,
		"/api/v1/app-update/file?platform=tv&sha256=" + strings.Repeat("0", len(sum)): 404,
	} {
		if r := f.do("GET", u, f.friendTok, nil); r.code != want {
			t.Errorf("%s: %d, want %d", u, r.code, want)
		}
	}
}

func TestAdminUpdates(t *testing.T) {
	t.Parallel()
	f := newFixture(t)
	withUpdates(t, f)
	device, peer := f.invite(map[string]any{}).token, f.linkServer(nil).token
	good := map[string]any{"enabled": true, "prerelease": false, "interval_hours": 48}
	for who, tok := range map[string]string{"friend": f.friendTok, "invited device": device, "linked server": peer} {
		for _, c := range []struct {
			method, path string
			body         any
		}{{"GET", "/api/v1/admin/updates", nil}, {"PUT", "/api/v1/admin/updates", good}, {"POST", "/api/v1/admin/updates/check", nil}} {
			if r := f.do(c.method, c.path, tok, c.body); r.code != http.StatusForbidden {
				t.Errorf("%s, %s %s: %d", who, c.method, c.path, r.code)
			}
		}
	}
	var st updates.Status
	r := f.do("GET", "/api/v1/admin/updates", f.adminTok, nil)
	r.json(t, &st)
	if r.code != 200 || st.Enabled || st.Chosen || st.IntervalHours != 24 || st.Installed != "v9.0.0" || st.Install != "docker" || st.Server != "unknown" ||
		len(st.Apps) != 1 || st.Apps[0].Source != "folder" || !strings.Contains(string(r.body), `"problems":[]`) || !strings.Contains(string(r.body), `"latest":null`) {
		t.Fatalf("default: %d %s", r.code, r.body)
	}
	if r := f.do("POST", "/api/v1/admin/updates/check", f.adminTok, nil); r.code != http.StatusConflict || !strings.Contains(string(r.body), "updates_off") {
		t.Fatalf("Check now while off: %d %s", r.code, r.body)
	}
	for _, body := range []map[string]any{
		{}, {"enabled": true, "prerelease": false}, {"enabled": true, "interval_hours": 24}, {"prerelease": false, "interval_hours": 24},
		{"enabled": true, "prerelease": false, "interval_hours": 0}, {"enabled": true, "prerelease": false, "interval_hours": 721},
		{"enabled": true, "prerelease": false, "interval_hours": 24, "surprise": 1},
	} {
		if r := f.do("PUT", "/api/v1/admin/updates", f.adminTok, body); r.code != http.StatusBadRequest {
			t.Errorf("PUT %v: %d %s, want 400", body, r.code, r.body)
		}
	}
	st = updates.Status{}
	r = f.do("PUT", "/api/v1/admin/updates", f.adminTok, good)
	r.json(t, &st)
	if r.code != 200 || !st.Enabled || !st.Chosen || st.IntervalHours != 48 || !st.Checking {
		t.Fatalf("turned on: %d %s", r.code, r.body)
	}
	if r := f.do("POST", "/api/v1/admin/updates/check", f.adminTok, nil); r.code != http.StatusAccepted {
		t.Fatalf("Check now: %d %s", r.code, r.body)
	}
}
