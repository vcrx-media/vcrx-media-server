// Package updates tells the admin about new server releases and offers the
// phone and TV apps their new versions.
//
// The server is the only thing that contacts the internet for it, and only
// after an admin turns checks on: then it reads this project's releases on
// GitHub every interval_hours, with a plain User-Agent that says nothing
// about the server. The apps ask only their own server. It keeps the newest
// apps in its cache, and offers one only when its SHA-256 is the one the
// release's SHA256SUMS.txt lists.
//
// With no internet, an admin puts the app files and SHA256SUMS.txt in the
// updates folder under the config directory, and they are offered with
// checks on or off.
//
// The server is not what the apps trust: each app checks a file's signer
// against its own before Android's installer opens.
package updates

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"io/fs"
	"log/slog"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"sync"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/podcasts"
)

var (
	// ErrOff is a check asked for while checks are off.
	ErrOff = errors.New("update checks are off")
	// ErrTooSoon is a check asked for within a minute of the last one.
	ErrTooSoon = errors.New("checked less than a minute ago")
	// ErrNotOffered is an app file the server does not offer (any more).
	ErrNotOffered = errors.New("not offered")
	// ErrBadInterval is an interval outside 1 to MaxIntervalHours.
	ErrBadInterval = errors.New("bad interval")
)

const (
	// MaxIntervalHours is the longest time between checks, 30 days.
	MaxIntervalHours = 720
	// DefaultIntervalHours is once a day.
	DefaultIntervalHours = 24

	minGap     = time.Minute
	retryAfter = time.Hour // after a failed check, when the interval is longer
	// lookBack is how many releases are tried for an app: the apps are
	// attached by hand some time after a release appears.
	lookBack = 3

	settingsKey = "updates"
	stateKey    = "updates_state"
)

// Settings are what an admin chooses.
type Settings struct {
	Enabled       bool `json:"enabled"`
	Prerelease    bool `json:"prerelease"`
	IntervalHours int  `json:"interval_hours"`
}

// Options configure a Service.
type Options struct {
	DB  *sql.DB
	Log *slog.Logger
	// Version is the running server's.
	Version string
	// Install is how the packaging says this server was installed (docker,
	// synology, linux, homebrew); empty when it does not say.
	Install string
	// Default holds until an admin chooses in Settings.
	Default Settings
	// Folder is where an admin puts app files by hand; CacheDir holds
	// downloaded ones.
	Folder, CacheDir string
	// BaseURL replaces GitHub, with Guard naming its host. Development only.
	BaseURL string
	Guard   podcasts.Guard
}

// state is what the last check found, kept so that a restart neither forgets
// it nor asks GitHub again.
type state struct {
	LastAttempt int64  `json:"last_attempt"`
	LastChecked int64  `json:"last_checked"`
	Error       string `json:"error"`
	// Latest is the channel's newest release; AppsPending is that it has no
	// apps attached yet.
	Latest      *Release `json:"latest"`
	AppsPending bool     `json:"apps_pending"`
	// Finished is the newest that is not a test release.
	Finished *Release `json:"finished"`
	// Apps is each platform's downloaded app.
	Apps map[string]download `json:"apps"`
}

// download is an app in the cache: the release it is from and its SHA-256.
type download struct {
	Release
	SHA256 string `json:"sha256"`
}

// Service is safe for concurrent use.
type Service struct {
	opt    Options
	client *client
	hash   hasher
	now    func() time.Time
	wake   chan struct{}

	mu       sync.Mutex
	settings Settings
	chosen   bool
	state    state
	asked    bool               // a check was asked for and has not started
	stop     context.CancelFunc // ends the check that is running; nil when none is
}

// New reads the saved choice and the last check's result. Nothing contacts
// the internet until Run.
func New(ctx context.Context, o Options) (*Service, error) {
	if o.Default.IntervalHours == 0 {
		o.Default.IntervalHours = DefaultIntervalHours
	}
	s := &Service{opt: o, client: newClient(o.BaseURL, o.Guard), now: time.Now, wake: make(chan struct{}, 1), settings: o.Default}
	var err error
	if s.chosen, err = s.load(ctx, settingsKey, &s.settings); err != nil {
		return nil, err
	}
	if _, err = s.load(ctx, stateKey, &s.state); err != nil {
		return nil, err
	}
	return s, nil
}

// load reads a settings row into dst; a missing or unreadable one leaves dst
// as it was.
func (s *Service) load(ctx context.Context, key string, dst any) (bool, error) {
	var raw string
	err := s.opt.DB.QueryRowContext(ctx, `SELECT value FROM settings WHERE key = ?`, key).Scan(&raw)
	if errors.Is(err, sql.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	if err := json.Unmarshal([]byte(raw), dst); err != nil {
		s.opt.Log.Warn("ignoring a saved setting that cannot be read", "key", key, "err", err)
		return false, nil
	}
	return true, nil
}

func (s *Service) store(ctx context.Context, key string, v any) error {
	b, err := json.Marshal(v)
	if err != nil {
		return err
	}
	_, err = s.opt.DB.ExecContext(ctx, `INSERT INTO settings (key, value, updated_at) VALUES (?, ?, ?)
		ON CONFLICT (key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at`, key, string(b), s.now().UnixMilli())
	return err
}

// Save keeps an admin's choice. Turning checks off, or changing the channel,
// ends a check that is running; turning them on, or changing the channel,
// starts one.
func (s *Service) Save(ctx context.Context, st Settings) error {
	if st.IntervalHours < 1 || st.IntervalHours > MaxIntervalHours {
		return ErrBadInterval
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if err := s.store(ctx, settingsKey, st); err != nil {
		return err
	}
	old := s.settings
	s.settings, s.chosen = st, true
	if s.stop != nil && (!st.Enabled || st.Prerelease != old.Prerelease) {
		s.stop()
	}
	if st.Enabled && (!old.Enabled || st.Prerelease != old.Prerelease) {
		s.askLocked()
	}
	return nil
}

// CheckNow asks for a check without waiting for it; Status says when it ends.
func (s *Service) CheckNow() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	switch {
	case !s.settings.Enabled:
		return ErrOff
	case s.asked || s.stop != nil:
		return nil
	case s.sinceLocked() < minGap:
		return ErrTooSoon
	}
	s.askLocked()
	return nil
}

func (s *Service) askLocked() {
	s.asked = true
	select {
	case s.wake <- struct{}{}:
	default:
	}
}

// sinceLocked is the time since the last check started. A clock set back
// since then counts as a long time.
func (s *Service) sinceLocked() time.Duration {
	if d := s.now().Sub(time.UnixMilli(s.state.LastAttempt)); d >= 0 {
		return d
	}
	return MaxIntervalHours * time.Hour
}

// Run checks when a check is due, until ctx ends.
func (s *Service) Run(ctx context.Context) {
	t := time.NewTicker(time.Minute)
	defer t.Stop()
	for {
		s.checkIfDue(ctx)
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		case <-s.wake:
		}
	}
}

func (s *Service) checkIfDue(ctx context.Context) {
	s.mu.Lock()
	set := s.settings
	wait := time.Duration(set.IntervalHours) * time.Hour
	if s.state.Error != "" {
		wait = min(wait, retryAfter)
	}
	due := set.Enabled && (s.asked || s.sinceLocked() >= wait)
	s.asked = false
	if !due {
		s.mu.Unlock()
		return
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	s.stop = cancel
	next := s.state
	next.LastAttempt = s.now().UnixMilli()
	s.mu.Unlock()

	err := s.check(ctx, set.Prerelease, &next)

	s.mu.Lock()
	defer s.mu.Unlock()
	s.stop = nil
	if ctx.Err() != nil {
		return // checks were turned off, the channel changed, or the server is stopping
	}
	next.Error = ""
	if err != nil {
		next.Error = words(err)
		s.opt.Log.Info("update check failed", "err", err)
	}
	s.state = next
	if err := s.store(ctx, stateKey, next); err != nil {
		s.opt.Log.Warn("could not keep the update check's result", "err", err)
		return // a restart goes back to the last result, which needs its files
	}
	s.prune(next)
}

// check asks GitHub and downloads what is new. When the list of releases
// cannot be read, nothing changes. Otherwise, for each platform:
//
//   - the newest of the releases lookAt picks that has the app is offered;
//   - an app that is offered already stays until a newer one is here, for as
//     long as its release is published, also when that release's files are
//     missing for a while or a download fails;
//   - an app whose release is gone from the list is not offered any more.
func (s *Service) check(ctx context.Context, prerelease bool, st *state) error {
	rels, err := s.client.releases(ctx, prerelease)
	if err != nil {
		return err
	}
	st.LastChecked = st.LastAttempt
	st.Latest, st.Finished, st.AppsPending = nil, nil, false
	old := st.Apps
	st.Apps = map[string]download{}
	if len(rels) == 0 {
		return nil
	}
	st.Latest = &rels[0]
	if i := slices.IndexFunc(rels, func(r Release) bool { return !r.Prerelease }); i >= 0 {
		st.Finished = &rels[i]
	}
	look := lookAt(rels)
	var errs []error
	for _, p := range Platforms {
		if d, ok := old[p]; ok && s.cached(p, d) != nil {
			if i := slices.IndexFunc(rels, func(r Release) bool { return r.Version == d.Version }); i >= 0 {
				st.Apps[p] = download{rels[i], d.SHA256}
			}
		}
		for i, r := range look {
			if d, ok := st.Apps[p]; ok && r.v.compare(d.v) < 0 {
				break // what is offered is newer, also when look does not have it
			}
			sum, err := s.fetch(ctx, p, r)
			if err != nil {
				errs = append(errs, err)
				break
			}
			if sum != "" {
				st.Apps[p] = download{r, sum}
				break
			}
			if st.Apps[p].Version == r.Version {
				break // it is offered already, and its files are only missing for now
			}
			st.AppsPending = st.AppsPending || i == 0
		}
	}
	return errors.Join(errs...)
}

// lookAt is the newest lookBack releases, and the newest lookBack finished
// ones, so that test releases without apps do not hide a finished one's.
func lookAt(rels []Release) []Release {
	var out []Release
	finished := 0
	for i, r := range rels {
		if i < lookBack || (!r.Prerelease && finished < lookBack) {
			out = append(out, r)
		}
		if !r.Prerelease {
			finished++
		}
	}
	return out
}

// fetch makes sure the cache holds r's app for platform, and returns its
// SHA-256. Empty without an error is a release that has no such app, or not
// yet its checksum.
func (s *Service) fetch(ctx context.Context, platform string, r Release) (string, error) {
	name := apkName(platform, r.tag())
	if !r.assets[name] || !r.assets[sumsName] {
		return "", nil
	}
	b, err := s.client.read(ctx, s.client.assetURL(r.tag(), sumsName), "", maxSumsBytes)
	if err != nil {
		return "", err
	}
	d := download{r, parseSums(b)[name]}
	if d.SHA256 == "" || s.cached(platform, d) != nil {
		return d.SHA256, nil
	}
	if err := os.MkdirAll(s.opt.CacheDir, 0o700); err != nil {
		return "", &problem{"The server cannot write to its cache folder.", err}
	}
	return d.SHA256, s.client.apk(ctx, r.tag(), name, s.cachePath(platform, d), d.SHA256)
}

// cachePath has the SHA-256 in the file's name, so one rename publishes an
// app with its checksum, and a release whose file was replaced does not touch
// the one that is offered.
func (s *Service) cachePath(platform string, d download) string {
	return filepath.Join(s.opt.CacheDir, "vcrx-"+platform+"-"+d.tag()+"-"+d.SHA256+".apk")
}

// partName is a download that has not finished, for os.CreateTemp.
const partName = "vcrx-download-*.part"

var ownRE = regexp.MustCompile(`^(?:vcrx-(?:tv|phone)-v(.+)-[0-9a-f]{64}\.apk|vcrx-download-[0-9]+\.part)$`)

// ownFile reports whether name is one this service gives a file in its cache.
func ownFile(name string) bool {
	m := ownRE.FindStringSubmatch(name)
	if m == nil {
		return false
	}
	_, ok := parseVersion(m[1])
	return ok || m[1] == ""
}

// cached is d's app for platform in the cache, checked, or nil.
func (s *Service) cached(platform string, d download) *App {
	path := s.cachePath(platform, d)
	v, ok := parseVersion(d.Version)
	sum, fi, err := s.hash.sum(path)
	if !ok || err != nil || sum != d.SHA256 {
		return nil
	}
	return &App{Platform: platform, Version: d.Version, Size: fi.Size(), SHA256: sum, Source: "release", v: v, path: path, fi: fi}
}

// prune removes the downloads that are not offered any more, and what an
// interrupted one left. It touches only files this service named.
func (s *Service) prune(st state) {
	keep := map[string]bool{}
	for p, d := range st.Apps {
		keep[filepath.Base(s.cachePath(p, d))] = true
	}
	entries, err := os.ReadDir(s.opt.CacheDir)
	if err != nil {
		return // nothing was ever downloaded
	}
	for _, e := range entries {
		if keep[e.Name()] || !e.Type().IsRegular() || !ownFile(e.Name()) {
			continue
		}
		if err := os.Remove(filepath.Join(s.opt.CacheDir, e.Name())); err != nil {
			s.opt.Log.Warn("could not remove an old app download", "err", err)
		}
	}
}

// newest is the highest version for platform, the first of equals.
func newest(apps []App, platform string) *App {
	var best *App
	for i, a := range apps {
		if a.Platform == platform && (best == nil || a.v.compare(best.v) > 0) {
			best = &apps[i]
		}
	}
	return best
}

// offers is the newest checked app for each platform, from the admin's
// folder and, while checks are on, from the last check's downloads.
func (s *Service) offers(set Settings, st state) (map[string]App, []string) {
	apps, problems := s.hash.scan(s.opt.Folder)
	out := map[string]App{}
	for _, p := range Platforms {
		all := slices.Clone(apps)
		if r, ok := st.Apps[p]; ok && set.Enabled && (set.Prerelease || !r.Prerelease) {
			if a := s.cached(p, r); a != nil {
				all = append(all, *a)
			}
		}
		if a := newest(all, p); a != nil {
			out[p] = *a
		}
	}
	return out, problems
}

func (s *Service) snapshot() (Settings, state) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.settings, s.state
}

// Offer is what one app is told.
type Offer struct {
	ChecksOn    bool  `json:"checks_on"`
	LastChecked int64 `json:"last_checked"`
	// App is nil when the server has none to offer.
	App   *App
	Notes string
}

// Offer is the newest app the server has for platform, whether or not the
// one asking already runs it.
func (s *Service) Offer(platform string) Offer {
	set, st := s.snapshot()
	o := Offer{ChecksOn: set.Enabled, LastChecked: st.LastChecked}
	offers, _ := s.offers(set, st)
	if a, ok := offers[platform]; ok {
		o.App = &a
		// The notes are the release's; a file from the folder has them only
		// when a check found the same version.
		for _, r := range []*Release{st.Latest, ptr(st.Apps[platform].Release)} {
			if r != nil && r.Version == a.Version {
				o.Notes = r.Notes
			}
		}
	}
	return o
}

func ptr[T any](v T) *T { return &v }

// Open opens the app for platform whose SHA-256 is sum, if it is the one
// offered now.
func (s *Service) Open(platform, sum string) (*os.File, App, error) {
	offers, _ := s.offers(s.snapshot())
	a, ok := offers[platform]
	if !ok || a.SHA256 != sum {
		return nil, App{}, ErrNotOffered
	}
	f, err := a.open()
	if errors.Is(err, fs.ErrNotExist) {
		return nil, App{}, ErrNotOffered
	}
	return f, a, err
}

// Status is everything Settings shows.
type Status struct {
	Settings
	// Chosen is that an admin has made a choice, which then holds over
	// vcrx.yaml.
	Chosen   bool `json:"chosen"`
	Checking bool `json:"checking"`
	// LastChecked is the last check GitHub answered, 0 for never. Error is
	// why the last one failed, empty when it did not.
	LastChecked int64  `json:"last_checked"`
	Error       string `json:"error"`

	Installed string `json:"installed"`
	Install   string `json:"install"`
	// Server is "current", "available", or "unknown": never checked, or a
	// build whose version is not a release's.
	Server string   `json:"server"`
	Latest *Release `json:"latest"`
	// Update is the finished release to update this server to: the newest one,
	// when it is newer than what runs. A test release has no server to install.
	Update *Release `json:"update"`

	AppsPending bool `json:"apps_pending"`
	// Apps are the apps offered now. Folder is the admin's folder and
	// Problems what is wrong with the files in it.
	Apps     []App    `json:"apps"`
	Folder   string   `json:"folder"`
	Problems []string `json:"problems"`
}

// Status reports the settings, the last check and what is offered.
func (s *Service) Status() Status {
	s.mu.Lock()
	set, st := s.settings, s.state
	out := Status{Settings: set, Chosen: s.chosen, Checking: s.asked || s.stop != nil}
	s.mu.Unlock()
	out.LastChecked, out.Error = st.LastChecked, st.Error
	out.Installed, out.Install, out.Folder = s.opt.Version, s.opt.Install, s.opt.Folder
	out.Server, out.Apps, out.Problems = "unknown", []App{}, []string{}
	have, known := parseInstalled(s.opt.Version)
	if set.Enabled && known && st.Finished != nil {
		if v, ok := parseVersion(st.Finished.Version); ok && v.compare(have) > 0 {
			out.Update = st.Finished
		}
	}
	latest, pending := st.Latest, st.AppsPending
	if latest != nil && latest.Prerelease && !set.Prerelease {
		// Test releases were turned off since the check. What is pending is the
		// test release's too.
		latest, pending = st.Finished, false
	}
	// Turned off, the last check's release is not news.
	if set.Enabled && latest != nil {
		out.Latest, out.AppsPending = latest, pending
		if v, ok := parseVersion(latest.Version); ok && known {
			out.Server = "current"
			if v.compare(have) > 0 {
				out.Server = "available"
			}
		}
	}
	offers, problems := s.offers(set, st)
	for _, p := range Platforms {
		if a, ok := offers[p]; ok {
			out.Apps = append(out.Apps, a)
		}
	}
	out.Problems = append(out.Problems, problems...)
	return out
}
