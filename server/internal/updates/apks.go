package updates

import (
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"regexp"
	"sync"
	"time"
)

// Platforms are the apps an update can be for, as their files are named.
var Platforms = []string{"tv", "phone"}

const sumsName = "SHA256SUMS.txt"

func apkName(platform, tag string) string { return "vcrx-" + platform + "-" + tag + ".apk" }

var apkRE = regexp.MustCompile(`^vcrx-(tv|phone)-v(.+)\.apk$`)

// App is an app file whose SHA-256 is the one its SHA256SUMS lists.
type App struct {
	Platform string `json:"platform"`
	Version  string `json:"version"`
	Size     int64  `json:"size"`
	SHA256   string `json:"sha256"`
	// Source is "folder" (the admin's updates folder) or "release" (downloaded).
	Source string `json:"source"`

	v     version
	path  string
	mtime time.Time
}

// hasher remembers files' SHA-256 for as long as their size and time stand,
// so a folder is not read again for every app that asks.
type hasher struct {
	mu   sync.Mutex
	seen map[string]hashed
}

type hashed struct {
	size  int64
	mtime time.Time
	sum   string
}

func (h *hasher) sum(path string, fi fs.FileInfo) (string, error) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if e, ok := h.seen[path]; ok && e.size == fi.Size() && e.mtime.Equal(fi.ModTime()) {
		return e.sum, nil
	}
	f, err := os.Open(path) //nolint:gosec // a name from listing the admin's folder or the server's own cache
	if err != nil {
		return "", err
	}
	defer func() { _ = f.Close() }()
	d := sha256.New()
	if _, err := io.Copy(d, io.LimitReader(f, maxAPK)); err != nil {
		return "", err
	}
	if h.seen == nil {
		h.seen = map[string]hashed{}
	}
	e := hashed{size: fi.Size(), mtime: fi.ModTime(), sum: hex.EncodeToString(d.Sum(nil))}
	h.seen[path] = e
	return e.sum, nil
}

// scan lists the apps in dir that match its SHA256SUMS.txt (or SHA256SUMS),
// and says what is wrong with the ones that do not. A missing dir is empty.
func (h *hasher) scan(dir, source string) (apps []App, problems []string) {
	entries, err := os.ReadDir(dir)
	if errors.Is(err, fs.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, []string{"The server cannot read this folder."}
	}
	sums := readSums(dir)
	for _, e := range entries {
		m := apkRE.FindStringSubmatch(e.Name())
		if m == nil {
			continue
		}
		v, ok := parseVersion(m[2])
		fi, err := e.Info()
		if !ok || err != nil || !fi.Mode().IsRegular() || fi.Size() > maxAPK {
			problems = append(problems, e.Name()+" is not a VCRX app file.")
			continue
		}
		want := sums[e.Name()]
		if want == "" {
			problems = append(problems, e.Name()+" is not listed in "+sumsName+".")
			continue
		}
		path := filepath.Join(dir, e.Name())
		got, err := h.sum(path, fi)
		if err != nil {
			problems = append(problems, "The server cannot read "+e.Name()+".")
			continue
		}
		if got != want {
			problems = append(problems, e.Name()+" does not match its checksum.")
			continue
		}
		apps = append(apps, App{Platform: m[1], Version: m[2], Size: fi.Size(), SHA256: got, Source: source, v: v, path: path, mtime: fi.ModTime()})
	}
	return apps, problems
}

func readSums(dir string) map[string]string {
	for _, name := range []string{sumsName, "SHA256SUMS"} {
		f, err := os.Open(filepath.Join(dir, name)) //nolint:gosec // a fixed name in the admin's folder or the server's own cache
		if err != nil {
			continue
		}
		b, err := io.ReadAll(io.LimitReader(f, maxSumsBytes))
		_ = f.Close()
		if err == nil {
			return parseSums(b)
		}
	}
	return nil
}

// open opens the app's file, if it is still the one that was checked.
func (a App) open() (*os.File, error) {
	f, err := os.Open(a.path)
	if err != nil {
		return nil, err
	}
	if fi, err := f.Stat(); err != nil || fi.Size() != a.Size || !fi.ModTime().Equal(a.mtime) {
		_ = f.Close()
		return nil, fs.ErrNotExist
	}
	return f, nil
}

// FileName is the app's name as a release attaches it.
func (a App) FileName() string { return apkName(a.Platform, "v"+a.Version) }

// ModTime is the file's time.
func (a App) ModTime() time.Time { return a.mtime }
