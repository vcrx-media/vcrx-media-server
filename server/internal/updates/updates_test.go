package updates

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/db"
	"github.com/pete-builds/vcrx-media-server/server/internal/podcasts"
)

// host stands in for GitHub: the release list and the files attached.
type host struct {
	*httptest.Server
	mu       sync.Mutex
	releases []map[string]any
	files    map[string][]byte // "v0.6.0/name"
	requests []*http.Request
	// override answers a request itself when it returns true.
	override func(w http.ResponseWriter, r *http.Request) bool
}

func newHost(t *testing.T) *host {
	t.Helper()
	h := &host{files: map[string][]byte{}}
	h.Server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h.mu.Lock()
		h.requests = append(h.requests, r.Clone(context.Background()))
		over, rels := h.override, h.releases
		b, ok := h.files[strings.TrimPrefix(r.URL.Path, "/"+repo+"/releases/download/")]
		h.mu.Unlock()
		switch {
		case over != nil && over(w, r):
		case r.URL.Path == "/repos/"+repo+"/releases":
			_ = json.NewEncoder(w).Encode(rels)
		case ok:
			_, _ = w.Write(b)
		default:
			http.NotFound(w, r)
		}
	}))
	t.Cleanup(h.Close)
	return h
}

func sumLine(name string, b []byte) string {
	s := sha256.Sum256(b)
	return hex.EncodeToString(s[:]) + "  " + name + "\n"
}

// publish adds a release. apps are the platforms whose files are attached.
func (h *host) publish(tag string, extra map[string]any, apps ...string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	sums := strings.Repeat("0", 64) + "  vcrx-server-" + tag + "-linux-amd64.tar.gz\n"
	assets := []map[string]any{{"name": sumsName, "state": "uploaded"}}
	for _, p := range apps {
		b := []byte("app " + p + " " + tag)
		h.files[tag+"/"+apkName(p, tag)] = b
		sums += sumLine(apkName(p, tag), b)
		assets = append(assets, map[string]any{"name": apkName(p, tag), "state": "uploaded"})
	}
	h.files[tag+"/"+sumsName] = []byte(sums)
	rel := map[string]any{"tag_name": tag, "draft": false, "prerelease": false, "published_at": "2026-12-29T02:10:13Z", "body": "Notes for " + tag, "assets": assets}
	for k, v := range extra {
		rel[k] = v
	}
	h.releases = append(h.releases, rel)
}

func (h *host) count() int {
	h.mu.Lock()
	defer h.mu.Unlock()
	return len(h.requests)
}

type fixture struct {
	*Service
	t     *testing.T
	clock time.Time
	opt   Options
}

func newFixture(t *testing.T, h *host, set Settings) *fixture {
	t.Helper()
	dir := t.TempDir()
	conn, err := db.Open(filepath.Join(dir, "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = conn.Close() })
	log := slog.New(slog.NewTextHandler(io.Discard, nil))
	if _, err := db.Migrate(context.Background(), conn, "", log); err != nil {
		t.Fatal(err)
	}
	f := &fixture{t: t, clock: time.UnixMilli(1_800_000_000_000), opt: Options{DB: conn, Log: log, Version: "v0.5.1", Default: set,
		Folder: filepath.Join(dir, "updates"), CacheDir: filepath.Join(dir, "cache")}}
	if h != nil {
		f.opt.BaseURL, f.opt.Guard = h.URL, podcasts.Guard{AllowHosts: []string{h.Listener.Addr().String()}}
	}
	f.restart()
	return f
}

// restart is the server starting again on the same database and folders.
func (f *fixture) restart() {
	f.t.Helper()
	s, err := New(context.Background(), f.opt)
	if err != nil {
		f.t.Fatal(err)
	}
	s.now = func() time.Time { return f.clock }
	f.Service = s
}

func (f *fixture) offered(platform string) string {
	if a := f.Offer(platform).App; a != nil {
		return a.Version
	}
	return ""
}

func (f *fixture) check() {
	f.t.Helper()
	f.clock = f.clock.Add(25 * time.Hour)
	f.checkIfDue(context.Background())
}

func (f *fixture) cacheFiles() []string {
	f.t.Helper()
	entries, err := os.ReadDir(f.opt.CacheDir)
	if err != nil {
		f.t.Fatal(err)
	}
	var names []string
	for _, e := range entries {
		names = append(names, e.Name())
	}
	return names
}

var on = Settings{Enabled: true, IntervalHours: 24}

func TestOffContactsNothing(t *testing.T) {
	t.Parallel()
	h := newHost(t)
	h.publish("v0.6.0", nil, "tv", "phone")
	f := newFixture(t, h, Settings{})
	f.check()
	if err := f.CheckNow(); !errors.Is(err, ErrOff) {
		t.Fatalf("Check now while off: %v", err)
	}
	f.check()
	if st := f.Status(); h.count() != 0 || st.Enabled || st.Latest != nil || st.Server != "unknown" || st.IntervalHours != 24 {
		t.Fatalf("%d requests, %+v", h.count(), st)
	}
	// Control: on, the same steps do ask.
	if err := f.Save(context.Background(), on); err != nil {
		t.Fatal(err)
	}
	f.checkIfDue(context.Background())
	if st := f.Status(); h.count() == 0 || st.Server != "available" || !st.Chosen {
		t.Fatalf("after turning on: %d requests, %+v", h.count(), st)
	}
	// Off again: the last check's release and apps are not offered.
	if err := f.Save(context.Background(), Settings{IntervalHours: 24}); err != nil {
		t.Fatal(err)
	}
	if st := f.Status(); st.Latest != nil || len(st.Apps) != 0 || f.offered("tv") != "" {
		t.Fatalf("after turning off: %+v", st)
	}
}

func TestCheckFindsAndDownloads(t *testing.T) {
	t.Parallel()
	h := newHost(t)
	h.publish("v0.5.1", nil, "tv", "phone")
	h.publish("v0.6.0", nil, "tv", "phone")
	h.publish("v0.7.0-rc.1", map[string]any{"prerelease": true}, "tv", "phone")
	h.publish("v0.8.0", map[string]any{"draft": true}, "tv", "phone")
	h.publish("nightly", nil)
	f := newFixture(t, h, on)
	f.check()
	st := f.Status()
	if st.Server != "available" || st.Latest == nil || st.Latest.Version != "0.6.0" || st.Latest.Notes != "Notes for v0.6.0" || st.Error != "" ||
		st.LastChecked != f.clock.UnixMilli() || st.AppsPending || len(st.Apps) != 2 || st.Checking {
		t.Fatalf("%+v", st)
	}
	o := f.Offer("tv")
	if o.App == nil || o.App.Version != "0.6.0" || o.App.Source != "release" || o.Notes != "Notes for v0.6.0" {
		t.Fatalf("%+v", o)
	}
	file, _, err := f.Open("tv", o.App.SHA256)
	if err != nil {
		t.Fatal(err)
	}
	b, _ := io.ReadAll(file)
	_ = file.Close()
	if string(b) != "app tv v0.6.0" {
		t.Fatalf("served %q", b)
	}
	if _, _, err := f.Open("phone", o.App.SHA256); !errors.Is(err, ErrNotOffered) {
		t.Fatalf("the TV's sum for the phone: %v", err)
	}
	// Nothing about this server goes out.
	h.mu.Lock()
	for _, r := range h.requests {
		if ua := r.Header.Get("User-Agent"); ua != "VCRX" {
			t.Errorf("User-Agent %q", ua)
		}
		for k := range r.Header {
			if k != "User-Agent" && k != "Accept" && k != "Accept-Encoding" {
				t.Errorf("%s sends header %s", r.URL, k)
			}
		}
		if r.URL.RawQuery != "" && r.URL.RawQuery != "per_page=20" {
			t.Errorf("query %q", r.URL.RawQuery)
		}
	}
	h.mu.Unlock()

	// A restart keeps the result and does not ask again before it is due.
	n := h.count()
	f.restart()
	f.checkIfDue(context.Background())
	if h.count() != n || f.offered("phone") != "0.6.0" || f.Status().Server != "available" {
		t.Fatalf("after a restart: %d requests more, offered %q", h.count()-n, f.offered("phone"))
	}
	// The test channel, then back: a test release is no longer offered.
	pre := on
	pre.Prerelease = true
	if err := f.Save(context.Background(), pre); err != nil {
		t.Fatal(err)
	}
	f.checkIfDue(context.Background())
	if f.offered("tv") != "0.7.0-rc.1" || f.Status().Latest.Version != "0.7.0-rc.1" {
		t.Fatalf("prerelease on: %q", f.offered("tv"))
	}
	if got := f.cacheFiles(); len(got) != 2 || !strings.Contains(strings.Join(got, " "), "vcrx-tv-v0.7.0-rc.1-") {
		t.Fatalf("the older downloads are still there: %v", got)
	}
	if err := f.Save(context.Background(), on); err != nil {
		t.Fatal(err)
	}
	if st := f.Status(); f.offered("tv") != "" || st.Latest == nil || st.Latest.Version != "0.6.0" {
		t.Fatalf("a test release is offered on the stable channel: %q", f.offered("tv"))
	}
	f.checkIfDue(context.Background())
	if f.offered("tv") != "0.6.0" {
		t.Fatalf("stable again: %q", f.offered("tv"))
	}
}

// With test releases on, a newer test release hides neither a finished server
// version nor a finished release's apps.
func TestATestReleaseHidesNothingFinished(t *testing.T) {
	h := newHost(t)
	h.publish("v0.5.1", nil, "tv")
	h.publish("v0.6.0", nil, "tv")
	for _, tag := range []string{"v0.7.0-rc.1", "v0.7.0-rc.2", "v0.7.0-rc.3", "v0.7.0-rc.4"} {
		h.publish(tag, map[string]any{"prerelease": true})
	}
	f := newFixture(t, h, Settings{Enabled: true, Prerelease: true, IntervalHours: 24})
	f.check()
	f.restart() // it is kept, too
	st := f.Status()
	if st.Latest == nil || st.Latest.Version != "0.7.0-rc.4" || st.Server != "available" {
		t.Errorf("the newest release: %+v, %s", st.Latest, st.Server)
	}
	if st.Update == nil || st.Update.Version != "0.6.0" || st.Update.Notes == "" {
		t.Errorf("the version to update this server to: %+v", st.Update)
	}
	if got := f.offered("tv"); got != "0.6.0" {
		t.Errorf("the TV app offered is %q", got)
	}
	f.opt.Version = "v0.6.0"
	f.restart()
	if st := f.Status(); st.Update != nil {
		t.Errorf("a server on the newest finished version is told to update to %+v", st.Update)
	}
	if err := f.Save(context.Background(), Settings{Prerelease: true, IntervalHours: 24}); err != nil {
		t.Fatal(err)
	}
	f.opt.Version = "v0.5.1"
	f.restart()
	if st := f.Status(); st.Update != nil {
		t.Errorf("checks are off, yet it says %+v", st.Update)
	}
}

// With test releases turned off after a check, the finished release that the
// check found is the latest one, also while GitHub cannot be asked again.
func TestWithoutTestReleasesTheFinishedOneIsTheLatest(t *testing.T) {
	h := newHost(t)
	h.publish("v0.6.0", nil, "tv")
	h.publish("v0.7.0-rc.1", map[string]any{"prerelease": true})
	f := newFixture(t, h, Settings{Enabled: true, Prerelease: true, IntervalHours: 24})
	f.check()
	if st := f.Status(); st.Latest == nil || st.Latest.Version != "0.7.0-rc.1" || !st.AppsPending {
		t.Fatalf("control: the latest is %+v, its apps pending %v", st.Latest, st.AppsPending)
	}
	if err := f.Save(context.Background(), Settings{Enabled: true, IntervalHours: 24}); err != nil {
		t.Fatal(err)
	}
	for installed, want := range map[string]string{"v0.5.1": "available", "v0.6.0": "current", "dev": "unknown"} {
		f.opt.Version = installed
		f.restart()
		st := f.Status()
		if st.Latest == nil || st.Latest.Version != "0.6.0" || st.Server != want || st.AppsPending {
			t.Errorf("on %s: latest %+v, %s, apps pending %v, want 0.6.0 and %s", installed, st.Latest, st.Server, st.AppsPending, want)
		}
		if (st.Update != nil) != (want == "available") {
			t.Errorf("on %s: the version to update to is %+v", installed, st.Update)
		}
	}
}

// A test release's app that is offered stays while newer test releases have
// none, also when so many came that it is not looked at any more: the finished
// release before it is older.
func TestNoOlderAppReplacesTheOneOffered(t *testing.T) {
	h := newHost(t)
	h.publish("v0.6.0", nil, "tv")
	h.publish("v0.7.0-rc.1", map[string]any{"prerelease": true}, "tv")
	f := newFixture(t, h, Settings{Enabled: true, Prerelease: true, IntervalHours: 24})
	f.check()
	had := f.cacheFiles()
	if got := f.offered("tv"); got != "0.7.0-rc.1" || len(had) != 1 {
		t.Fatalf("control: offered %q, files %v", got, had)
	}
	for _, tag := range []string{"v0.7.0-rc.2", "v0.7.0-rc.3", "v0.7.0-rc.4"} {
		h.publish(tag, map[string]any{"prerelease": true})
	}
	f.check()
	if got := f.offered("tv"); got != "0.7.0-rc.1" {
		t.Errorf("offered %q", got)
	}
	if got := f.cacheFiles(); !slices.Equal(got, had) {
		t.Errorf("files %v, want %v", got, had)
	}
	h.publish("v0.7.0", nil, "tv")
	f.check()
	if got := f.offered("tv"); got != "0.7.0" {
		t.Errorf("a newer app is out, offered %q", got)
	}
}

// The apps are attached by hand after a release appears: first none, then the
// files without their checksums, then all of it.
func TestAppsNotAttachedYet(t *testing.T) {
	t.Parallel()
	h := newHost(t)
	h.publish("v0.5.2", nil, "tv", "phone")
	h.publish("v0.6.0", nil)
	f := newFixture(t, h, on)
	f.check()
	if st := f.Status(); st.Latest.Version != "0.6.0" || !st.AppsPending || st.Error != "" || f.offered("tv") != "0.5.2" {
		t.Fatalf("no apps yet: %+v", st)
	}
	h.releases = h.releases[:1]
	h.publish("v0.6.0", nil, "tv", "phone")
	whole := h.files["v0.6.0/"+sumsName]
	h.files["v0.6.0/"+sumsName] = []byte(strings.Repeat("0", 64) + "  other\n")
	f.check()
	if st := f.Status(); !st.AppsPending || st.Error != "" || f.offered("tv") != "0.5.2" {
		t.Fatalf("no checksums yet: %+v", st)
	}
	h.files["v0.6.0/"+sumsName] = whole
	f.check()
	if st := f.Status(); st.AppsPending || f.offered("tv") != "0.6.0" || f.offered("phone") != "0.6.0" {
		t.Fatalf("attached: %+v", st)
	}
}

// Whatever goes wrong, the last good app stays offered, a bad one never is,
// and the failure is said in words.
func TestFailuresKeepTheLastGoodOffer(t *testing.T) {
	t.Parallel()
	list := func(r *http.Request) bool { return strings.HasSuffix(r.URL.Path, "/releases") }
	apk := func(r *http.Request) bool { return strings.HasSuffix(r.URL.Path, ".apk") }
	for name, c := range map[string]struct {
		override func(w http.ResponseWriter, r *http.Request) bool
		want     string
		answered bool // GitHub answered, so last_checked moves
	}{
		"rate limited": {func(w http.ResponseWriter, r *http.Request) bool { w.WriteHeader(403); return true }, "too many requests", false},
		"error":        {func(w http.ResponseWriter, r *http.Request) bool { w.WriteHeader(500); return true }, "error (500)", false},
		"not JSON": {func(w http.ResponseWriter, r *http.Request) bool {
			_, _ = io.WriteString(w, "<html>")
			return list(r)
		}, "could not be read", false},
		"endless list": {func(w http.ResponseWriter, r *http.Request) bool {
			if !list(r) {
				return false
			}
			for range maxListBytes/1024 + 2 {
				_, _ = w.Write(make([]byte, 1024))
			}
			return true
		}, "too large", false},
		"wrong file": {func(w http.ResponseWriter, r *http.Request) bool {
			if apk(r) {
				_, _ = io.WriteString(w, "something else")
			}
			return apk(r)
		}, "does not match its checksum", true},
		"cut off": {func(w http.ResponseWriter, r *http.Request) bool {
			if apk(r) {
				w.Header().Set("Content-Length", "1000")
				_, _ = io.WriteString(w, "app")
			}
			return apk(r)
		}, "cut short", true},
		"too large": {func(w http.ResponseWriter, r *http.Request) bool {
			if apk(r) {
				w.Header().Set("Content-Length", fmt.Sprint(maxAPK+1))
			}
			return apk(r)
		}, "too large", true},
		"redirect to the home network": {func(w http.ResponseWriter, r *http.Request) bool {
			http.Redirect(w, r, "http://192.168.1.1/", http.StatusFound)
			return true
		}, "could not be reached", false},
	} {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			h := newHost(t)
			h.publish("v0.6.0", nil, "tv", "phone")
			f := newFixture(t, h, on)
			f.check()
			good := f.clock.UnixMilli()
			h.publish("v0.7.0", nil, "tv", "phone")
			h.override = c.override
			f.check()
			st := f.Status()
			if !strings.Contains(st.Error, c.want) || f.offered("tv") != "0.6.0" || f.offered("phone") != "0.6.0" || (st.LastChecked != good) != c.answered {
				t.Fatalf("offered %q, %+v", f.offered("tv"), st)
			}
			if parts, _ := filepath.Glob(filepath.Join(f.opt.CacheDir, "*.part")); len(parts) != 0 {
				t.Fatalf("left behind: %v", parts)
			}
			// It tries again within the hour, not a day later.
			h.override = nil
			f.clock = f.clock.Add(61 * time.Minute)
			f.checkIfDue(context.Background())
			if st := f.Status(); st.Error != "" || f.offered("tv") != "0.7.0" {
				t.Fatalf("once GitHub is back: offered %q, %+v", f.offered("tv"), st)
			}
		})
	}
}

// attach changes what a published release holds: its assets, and the files
// behind them (nil for one that is gone).
func (h *host) attach(tag string, assets []string, files map[string][]byte) {
	h.mu.Lock()
	defer h.mu.Unlock()
	for _, r := range h.releases {
		if r["tag_name"] == tag {
			list := []map[string]any{}
			for _, a := range assets {
				list = append(list, map[string]any{"name": a, "state": "uploaded"})
			}
			r["assets"] = list
		}
	}
	for name, b := range files {
		if b == nil {
			delete(h.files, tag+"/"+name)
			continue
		}
		h.files[tag+"/"+name] = b
	}
}

// A release job that runs again takes the checksums, or the apps, away for a
// while. What is offered stays, and never goes back to an older version.
func TestFilesMissingForAWhile(t *testing.T) {
	t.Parallel()
	const tag = "v0.6.0"
	tv, phone := apkName("tv", tag), apkName("phone", tag)
	for name, change := range map[string]func(h *host){
		"no checksum file": func(h *host) { h.attach(tag, []string{tv, phone}, nil) },
		"no lines for the apps": func(h *host) {
			h.attach(tag, []string{tv, phone, sumsName}, map[string][]byte{sumsName: []byte(sumLine("other", nil))})
		},
		"no apps": func(h *host) { h.attach(tag, []string{sumsName}, nil) },
	} {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			h := newHost(t)
			h.publish("v0.5.2", nil, "tv", "phone")
			h.publish(tag, nil, "tv", "phone")
			f := newFixture(t, h, on)
			f.check()
			change(h)
			f.check()
			if st := f.Status(); st.Error != "" || st.AppsPending || f.offered("tv") != "0.6.0" || f.offered("phone") != "0.6.0" {
				t.Fatalf("offered %q and %q, %+v", f.offered("tv"), f.offered("phone"), st)
			}
			// It holds for as long as it takes, a restart included.
			f.restart()
			f.check()
			if a := f.Offer("tv").App; a == nil || a.Version != "0.6.0" {
				t.Fatalf("a check later: %+v", a)
			}
		})
	}
}

// An app goes when its release does, and only then.
func TestOfferEndsWithItsRelease(t *testing.T) {
	t.Parallel()
	h := newHost(t)
	h.publish("v0.5.2", nil, "tv")
	h.publish("v0.6.0", nil, "tv", "phone")
	f := newFixture(t, h, on)
	f.check()
	// Later releases without apps, more of them than a first search looks
	// through: the app is still the newest there is.
	for _, tag := range []string{"v0.6.1", "v0.6.2", "v0.6.3", "v0.6.4"} {
		h.publish(tag, nil)
	}
	f.check()
	if st := f.Status(); f.offered("tv") != "0.6.0" || f.offered("phone") != "0.6.0" || !st.AppsPending {
		t.Fatalf("published still: %q and %q", f.offered("tv"), f.offered("phone"))
	}
	// A check that fails takes nothing away.
	h.releases = h.releases[:1]
	h.override = func(w http.ResponseWriter, _ *http.Request) bool { w.WriteHeader(500); return true }
	f.check()
	if f.offered("tv") != "0.6.0" {
		t.Fatalf("after a failed check: %q", f.offered("tv"))
	}
	// Withdrawn: the TV goes back to the release before, the phone has none.
	h.override = nil
	f.check()
	if f.offered("tv") != "0.5.2" || f.offered("phone") != "" {
		t.Fatalf("withdrawn: %q and %q", f.offered("tv"), f.offered("phone"))
	}
	h.releases = nil
	f.check()
	if f.offered("tv") != "" || len(f.cacheFiles()) != 0 {
		t.Fatalf("all withdrawn: %q, %v", f.offered("tv"), f.cacheFiles())
	}
}

// The files of a release are replaced and only one new download works: the
// other platform keeps its good app, and the one that worked changes.
func TestOnePlatformsFailureLeavesTheOther(t *testing.T) {
	t.Parallel()
	const tag = "v0.6.0"
	tv, phone := apkName("tv", tag), apkName("phone", tag)
	h := newHost(t)
	h.publish(tag, nil, "tv", "phone")
	f := newFixture(t, h, on)
	f.check()
	old := f.Offer("tv").App.SHA256
	sums := sumLine(tv, []byte("a new tv app")) + sumLine(phone, []byte("a new phone app"))
	files := map[string][]byte{sumsName: []byte(sums), tv: []byte("half"), phone: []byte("a new phone app")}
	h.attach(tag, []string{tv, phone, sumsName}, files)
	f.check()
	if a := f.Offer("tv").App; f.Status().Error == "" || a == nil || a.SHA256 != old {
		t.Fatalf("the TV app: %+v, %q", a, f.Status().Error)
	}
	if a := f.Offer("phone").App; a == nil || sumLine(phone, []byte("a new phone app")) != a.SHA256+"  "+phone+"\n" {
		t.Fatalf("the phone app: %+v", a)
	}
	if got := f.cacheFiles(); len(got) != 2 {
		t.Fatalf("in the cache: %v", got)
	}
	// The TV app works the next time. Until that check ends, the app that was
	// offered still is, although the new one is here already.
	var during *App
	files[tv], files[phone] = []byte("a new tv app"), []byte("a newer phone app")
	files[sumsName] = []byte(sumLine(tv, files[tv]) + sumLine(phone, files[phone]))
	h.attach(tag, []string{tv, phone, sumsName}, files)
	h.override = func(_ http.ResponseWriter, r *http.Request) bool {
		if strings.HasSuffix(r.URL.Path, phone) {
			during = f.Offer("tv").App
		}
		return false
	}
	f.check()
	if during == nil || during.SHA256 != old {
		t.Fatalf("during the check: %+v", during)
	}
	if a := f.Offer("tv").App; a == nil || a.SHA256 == old || f.Status().Error != "" {
		t.Fatalf("after it: %+v, %q", a, f.Status().Error)
	}
}

// Even with one directory for both, only the service's own files are deleted.
func TestPruneDeletesOnlyItsOwn(t *testing.T) {
	t.Parallel()
	h := newHost(t)
	h.publish("v0.6.0", nil, "tv")
	f := newFixture(t, h, on)
	f.opt.Folder = f.opt.CacheDir
	f.restart()
	mine := []string{apkName("tv", "v0.5.9"), sumsName, "holiday.jpg", "v0.5.9", "vcrx-tv-v0.5.9-abc.apk", "notes.part",
		"vcrx-tv-vbackup-" + strings.Repeat("a", 64) + ".apk"}
	if err := os.MkdirAll(filepath.Join(f.opt.CacheDir, "v0.5.9"), 0o700); err != nil {
		t.Fatal(err)
	}
	left := []string{"vcrx-download-123.part", "vcrx-tv-v0.5.8-" + strings.Repeat("a", 64) + ".apk"}
	for _, n := range append(left, mine...) {
		if n == "v0.5.9" {
			n = filepath.Join(n, "keep")
		}
		if err := os.WriteFile(filepath.Join(f.opt.CacheDir, n), []byte("x"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	f.check()
	got := strings.Join(f.cacheFiles(), " ")
	for _, n := range mine {
		if !strings.Contains(got, n) {
			t.Errorf("%s was deleted", n)
		}
	}
	for _, n := range left {
		if strings.Contains(got, n) {
			t.Errorf("%s is still there", n)
		}
	}
	if _, err := os.Stat(filepath.Join(f.opt.CacheDir, "v0.5.9", "keep")); err != nil || f.offered("tv") != "0.6.0" {
		t.Errorf("%v, offered %q", err, f.offered("tv"))
	}
}

func TestNoRoomForTheDownload(t *testing.T) {
	t.Parallel()
	h := newHost(t)
	h.publish("v0.6.0", nil, "tv")
	f := newFixture(t, h, on)
	// A file where the cache folder should be: nothing can be written there.
	if err := os.WriteFile(f.opt.CacheDir, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	f.check()
	if st := f.Status(); !strings.Contains(st.Error, "cache folder") || st.Server != "available" || len(st.Apps) != 0 {
		t.Fatalf("%+v", st)
	}
}

// Production reads GitHub over https and is never led away from it.
func TestNoRedirectAwayFromHTTPS(t *testing.T) {
	t.Parallel()
	c := newClient("", podcasts.Guard{})
	to := func(u string) error {
		r, _ := http.NewRequest(http.MethodGet, u, nil)
		return c.http.CheckRedirect(r, nil)
	}
	if err := to("http://example.com/x"); !podcasts.Refused(err) {
		t.Errorf("http: %v", err)
	}
	if err := to("https://127.0.0.1/x"); !podcasts.Refused(err) {
		t.Errorf("loopback: %v", err)
	}
	if err := to("https://release-assets.githubusercontent.com/x"); err != nil {
		t.Errorf("GitHub's own file host: %v", err)
	}
	if c.assetURL("v0.6.0", "vcrx-tv-v0.6.0.apk") != "https://github.com/vcrx-media/vcrx-media-server/releases/download/v0.6.0/vcrx-tv-v0.6.0.apk" {
		t.Error(c.assetURL("v0.6.0", "vcrx-tv-v0.6.0.apk"))
	}
}

// Turning checks off stops the one that is running, and its result is dropped.
func TestTurningOffStopsACheck(t *testing.T) {
	t.Parallel()
	h := newHost(t)
	h.publish("v0.6.0", nil, "tv")
	started, gone := make(chan struct{}), make(chan struct{})
	h.override = func(w http.ResponseWriter, r *http.Request) bool {
		if strings.HasSuffix(r.URL.Path, ".apk") {
			w.(http.Flusher).Flush()
			close(started)
			<-r.Context().Done()
			close(gone)
			return true
		}
		return false
	}
	f := newFixture(t, h, on)
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() { f.Run(ctx); close(done) }()
	defer func() { cancel(); <-done }()
	wait := func(c chan struct{}, what string) {
		t.Helper()
		select {
		case <-c:
		case <-time.After(20 * time.Second):
			t.Fatal(what)
		}
	}
	wait(started, "the check never reached the download")
	if !f.Status().Checking {
		t.Error("not shown as checking")
	}
	if err := f.CheckNow(); err != nil {
		t.Errorf("Check now during a check: %v", err)
	}
	if err := f.Save(context.Background(), Settings{IntervalHours: 24}); err != nil {
		t.Fatal(err)
	}
	wait(gone, "the download went on after checks were turned off")
	for deadline := time.Now().Add(20 * time.Second); f.Status().Checking; time.Sleep(5 * time.Millisecond) {
		if time.Now().After(deadline) {
			t.Fatal("still checking")
		}
	}
	if _, st := f.snapshot(); st.LastAttempt != 0 || st.Latest != nil {
		t.Fatalf("the stopped check's result was kept: %+v", st)
	}
}

func TestCheckNow(t *testing.T) {
	t.Parallel()
	h := newHost(t)
	h.publish("v0.6.0", nil)
	f := newFixture(t, h, on)
	f.check()
	n := h.count()
	if err := f.CheckNow(); !errors.Is(err, ErrTooSoon) {
		t.Fatalf("at once: %v", err)
	}
	f.clock = f.clock.Add(2 * time.Minute)
	if f.checkIfDue(context.Background()); h.count() != n {
		t.Fatal("checked before it was due")
	}
	if err := f.CheckNow(); err != nil || !f.Status().Checking {
		t.Fatalf("two minutes later: %v", err)
	}
	if f.checkIfDue(context.Background()); h.count() == n || f.Status().Checking {
		t.Fatal("did not check")
	}
	// A clock that was set back does not stop checks until it catches up.
	n, f.clock = h.count(), f.clock.Add(-1000*time.Hour)
	if f.checkIfDue(context.Background()); h.count() == n {
		t.Fatal("did not check after the clock went back")
	}
	for _, hours := range []int{0, -1, MaxIntervalHours + 1} {
		if err := f.Save(context.Background(), Settings{Enabled: true, IntervalHours: hours}); !errors.Is(err, ErrBadInterval) {
			t.Errorf("interval %d: %v", hours, err)
		}
	}
}

func TestFolder(t *testing.T) {
	t.Parallel()
	f := newFixture(t, nil, Settings{})
	if st := f.Status(); len(st.Apps) != 0 || len(st.Problems) != 0 {
		t.Fatalf("no folder: %+v", st)
	}
	if err := os.Mkdir(f.opt.Folder, 0o755); err != nil {
		t.Fatal(err)
	}
	at := time.UnixMilli(1_700_000_000_000)
	write := func(name, body string) {
		t.Helper()
		p := filepath.Join(f.opt.Folder, name)
		if err := os.WriteFile(p, []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
		at = at.Add(time.Second)
		if err := os.Chtimes(p, at, at); err != nil {
			t.Fatal(err)
		}
	}
	tv, phone, older := "vcrx-tv-v0.6.0.apk", "vcrx-phone-v0.6.0.apk", "vcrx-tv-v0.5.9.apk"
	write(tv, "the tv app")
	write(older, "an older tv app")
	write(phone, "half a pho")
	write("vcrx-tv-vlatest.apk", "x")
	write("holiday.apk", "not ours, not mentioned")
	if err := os.Symlink(filepath.Join(f.opt.Folder, tv), filepath.Join(f.opt.Folder, "vcrx-tv-v0.9.0.apk")); err != nil {
		t.Fatal(err)
	}
	if got := strings.Join(f.Status().Problems, " "); f.offered("tv") != "" || !strings.Contains(got, tv+" is not listed in SHA256SUMS.txt") {
		t.Fatalf("without checksums: %q, %s", f.offered("tv"), got)
	}
	sums := sumLine(tv, []byte("the tv app")) + sumLine(older, []byte("an older tv app")) + sumLine(phone, []byte("half a phone app")) + sumLine("vcrx-tv-v0.9.0.apk", []byte("the tv app"))
	write("SHA256SUMS", sums)
	got := strings.Join(f.Status().Problems, " ")
	if f.offered("tv") != "0.6.0" || f.offered("phone") != "" || !strings.Contains(got, phone+" does not match") ||
		!strings.Contains(got, "vcrx-tv-vlatest.apk is not") || !strings.Contains(got, "vcrx-tv-v0.9.0.apk is not") || strings.Contains(got, "holiday") {
		t.Fatalf("offered %q and %q, problems %s", f.offered("tv"), f.offered("phone"), got)
	}
	// The copy finishes.
	write(phone, "half a phone app")
	if f.offered("phone") != "0.6.0" {
		t.Fatalf("the finished copy: %q", f.offered("phone"))
	}
	// A file swapped after it was checked is not served under the old sum.
	a := f.Offer("tv").App
	write(tv, "THE TV APP")
	if _, err := a.open(); !os.IsNotExist(err) {
		t.Fatalf("a swapped file opened: %v", err)
	}
	if _, _, err := f.Open("tv", a.SHA256); !errors.Is(err, ErrNotOffered) || f.offered("tv") != "0.5.9" {
		t.Fatalf("swapped: %v, offered %q", err, f.offered("tv"))
	}
}

// Another file with the same name, size and time is another file.
func TestSwappedFileOfTheSameSizeAndTime(t *testing.T) {
	t.Parallel()
	f := newFixture(t, nil, Settings{})
	if err := os.Mkdir(f.opt.Folder, 0o755); err != nil {
		t.Fatal(err)
	}
	name, at := apkName("tv", "v0.6.0"), time.UnixMilli(1_700_000_000_000)
	path := filepath.Join(f.opt.Folder, name)
	put := func(p, body string) {
		t.Helper()
		if err := os.WriteFile(p, []byte(body), 0o600); err != nil {
			t.Fatal(err)
		}
		if err := os.Chtimes(p, at, at); err != nil {
			t.Fatal(err)
		}
	}
	put(filepath.Join(f.opt.Folder, sumsName), sumLine(name, []byte("the tv app")))
	put(path, "the tv app")
	a := f.Offer("tv").App
	if a == nil {
		t.Fatal("not offered")
	}
	put(path+".new", "THE TV APP")
	if err := os.Rename(path+".new", path); err != nil {
		t.Fatal(err)
	}
	if _, err := a.open(); !os.IsNotExist(err) {
		t.Errorf("the other file opened as the one that was hashed: %v", err)
	}
	if got := f.offered("tv"); got != "" {
		t.Errorf("offered %q under the old checksum", got)
	}
}

// checksumFileNotRead puts a checksum file that is not a plain one in the
// admin's folder with put, and checks that it is refused and does not hang.
func checksumFileNotRead(t *testing.T, put func(sums, path string) error) {
	t.Helper()
	name := apkName("tv", "v0.6.0")
	f := newFixture(t, nil, Settings{})
	outside := filepath.Join(t.TempDir(), "sums")
	for p, b := range map[string]string{outside: sumLine(name, []byte("app")), filepath.Join(f.opt.Folder, name): "app"} {
		if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, []byte(b), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	if err := put(outside, filepath.Join(f.opt.Folder, sumsName)); err != nil {
		t.Skipf("cannot make one here: %v", err)
	}
	done := make(chan Status, 1)
	go func() { done <- f.Status() }()
	select {
	case st := <-done:
		if len(st.Apps) != 0 || !strings.Contains(strings.Join(st.Problems, " "), sumsName+" is not a plain file") {
			t.Fatalf("%+v", st)
		}
	case <-time.After(20 * time.Second):
		t.Fatal("still waiting for the checksum file")
	}
}

func TestChecksumFileIsNotALink(t *testing.T) {
	t.Parallel()
	checksumFileNotRead(t, os.Symlink)
}

// The folder and the downloads together: the higher version is offered.
func TestFolderAndReleaseTheNewerWins(t *testing.T) {
	t.Parallel()
	h := newHost(t)
	h.publish("v0.6.0", nil, "tv")
	f := newFixture(t, h, on)
	f.check()
	if err := os.Mkdir(f.opt.Folder, 0o755); err != nil {
		t.Fatal(err)
	}
	for _, v := range []struct{ tag, want string }{{"v0.5.9", "release"}, {"v0.6.0", "folder"}, {"v0.6.1", "folder"}} {
		name := apkName("tv", v.tag)
		if err := os.WriteFile(filepath.Join(f.opt.Folder, name), []byte(v.tag), 0o600); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(f.opt.Folder, sumsName), []byte(sumLine(name, []byte(v.tag))), 0o600); err != nil {
			t.Fatal(err)
		}
		if a := f.Offer("tv").App; a == nil || a.Source != v.want {
			t.Errorf("folder has %s: %+v, want the %s one", v.tag, a, v.want)
		}
	}
}

func TestVersions(t *testing.T) {
	t.Parallel()
	order := []string{"0.4.9", "0.5.0-alpha", "0.5.0-alpha.1", "0.5.0-beta", "0.5.0-rc.2", "0.5.0-rc.10", "0.5.0", "0.5.1", "0.10.0", "1.0.0"}
	for i, a := range order {
		for j, b := range order {
			x, ok1 := parseVersion(a)
			y, ok2 := parseVersion("v" + b)
			if !ok1 || !ok2 || x.compare(y) != sign(i-j) {
				t.Errorf("%s against %s: %d", a, b, x.compare(y))
			}
		}
	}
	for _, bad := range []string{"", "dev", "1.2", "v1.2.3.4", "1.2.3-", "v1.2.3/../x", "1.2.3 "} {
		if _, ok := parseVersion(bad); ok {
			t.Errorf("%q parsed", bad)
		}
	}
	for in, want := range map[string]string{"v0.5.1": "0.5.1", "v0.5.1-3-g1a2b3c4": "0.5.1", "v0.5.1-3-g1a2b3c4-dirty": "0.5.1", "v0.5.1-dirty": "0.5.1", "v0.6.0-rc.1-2-g1a2b3c4": "0.6.0-rc.1"} {
		got, ok := parseInstalled(in)
		if w, _ := parseVersion(want); !ok || got != w {
			t.Errorf("%s read as %+v", in, got)
		}
	}
}

func TestSumsAndNotes(t *testing.T) {
	t.Parallel()
	a, b := strings.Repeat("a", 64), strings.Repeat("B", 64)
	got := parseSums([]byte(a + "  one.apk\r\n" + b + " *two.apk\n" + a + "  twice.apk\n" + b + "  twice.apk\nshort  x\n\n" + a + "\n" + a + "  one.apk\n"))
	if len(got) != 2 || got["one.apk"] != a || got["two.apk"] != strings.ToLower(b) {
		t.Errorf("sums: %v", got)
	}
	if got := plainNotes("One\r\n\x1b[31mtwo\u202e\tthree\u200b  "); got != "One\n[31mtwo three" {
		t.Errorf("notes: %q", got)
	}
	if got := plainNotes(strings.Repeat("é", maxNotes+10)); len([]rune(got)) != maxNotes+1 {
		t.Errorf("long notes: %d characters", len([]rune(got)))
	}
}
