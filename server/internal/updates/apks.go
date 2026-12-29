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
	"syscall"
	"time"
)

// Platforms are the apps an update can be for, as their files are named.
var Platforms = []string{"tv", "phone"}

const sumsName = "SHA256SUMS.txt"

func apkName(platform, tag string) string { return "vcrx-" + platform + "-" + tag + ".apk" }

// errNotPlain is a file that is a link, a pipe, a device or too large.
var errNotPlain = errors.New("not a plain file")

var apkRE = regexp.MustCompile(`^vcrx-(tv|phone)-v(.+)\.apk$`)

// App is an app file whose SHA-256 is the one its SHA256SUMS lists.
type App struct {
	Platform string `json:"platform"`
	Version  string `json:"version"`
	Size     int64  `json:"size"`
	SHA256   string `json:"sha256"`
	// Source is "folder" (the admin's updates folder) or "release" (downloaded).
	Source string `json:"source"`

	v    version
	path string
	fi   fs.FileInfo // the file that was hashed
}

// hasher remembers files' SHA-256 for as long as they are the same file with
// the same size and time, so a folder is not read again for every app that asks.
type hasher struct {
	mu   sync.Mutex
	seen map[string]hashed
}

type hashed struct {
	fi  fs.FileInfo
	sum string
}

func unchanged(a, b fs.FileInfo) bool {
	return os.SameFile(a, b) && a.Size() == b.Size() && a.ModTime().Equal(b.ModTime())
}

// openPlain opens a regular file. A link is refused, so the admin's folder
// cannot make the server read another place, and so is a pipe or a device,
// which could block for ever; both also when they take the file's place just
// before it is opened.
func openPlain(path string) (*os.File, fs.FileInfo, error) {
	before, err := os.Lstat(path)
	if err != nil {
		return nil, nil, err
	}
	if !before.Mode().IsRegular() {
		return nil, nil, errNotPlain
	}
	f, err := os.OpenFile(path, os.O_RDONLY|syscall.O_NONBLOCK, 0) //nolint:gosec // a name from listing the admin's folder or the server's own cache
	if err != nil {
		return nil, nil, err
	}
	fi, err := f.Stat()
	if err == nil && !os.SameFile(before, fi) {
		err = errNotPlain
	}
	if err != nil {
		_ = f.Close()
		return nil, nil, err
	}
	return f, fi, nil
}

// sum is the SHA-256 of the file at path, and which file that was.
func (h *hasher) sum(path string) (string, fs.FileInfo, error) {
	h.mu.Lock()
	defer h.mu.Unlock()
	f, fi, err := openPlain(path)
	if err != nil {
		return "", nil, err
	}
	defer func() { _ = f.Close() }()
	if e, ok := h.seen[path]; ok && unchanged(e.fi, fi) {
		return e.sum, fi, nil
	}
	if fi.Size() > maxAPK {
		return "", nil, errNotPlain
	}
	d := sha256.New()
	if _, err := io.Copy(d, io.LimitReader(f, maxAPK)); err != nil {
		return "", nil, err
	}
	if h.seen == nil {
		h.seen = map[string]hashed{}
	}
	e := hashed{fi: fi, sum: hex.EncodeToString(d.Sum(nil))}
	h.seen[path] = e
	return e.sum, fi, nil
}

// scan lists the apps in the admin's folder that match its SHA256SUMS.txt (or
// SHA256SUMS), and says what is wrong with the ones that do not. A missing
// folder is empty.
func (h *hasher) scan(dir string) (apps []App, problems []string) {
	entries, err := os.ReadDir(dir)
	if errors.Is(err, fs.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, []string{"The server cannot read this folder."}
	}
	sums, problems := readSums(dir)
	for _, e := range entries {
		m := apkRE.FindStringSubmatch(e.Name())
		if m == nil {
			continue
		}
		v, ok := parseVersion(m[2])
		if !ok || !e.Type().IsRegular() {
			problems = append(problems, e.Name()+" is not a VCRX app file.")
			continue
		}
		want := sums[e.Name()]
		if want == "" {
			problems = append(problems, e.Name()+" is not listed in "+sumsName+".")
			continue
		}
		path := filepath.Join(dir, e.Name())
		got, fi, err := h.sum(path)
		switch {
		case errors.Is(err, errNotPlain):
			problems = append(problems, e.Name()+" is not a VCRX app file.")
		case err != nil:
			problems = append(problems, "The server cannot read "+e.Name()+".")
		case got != want:
			problems = append(problems, e.Name()+" does not match its checksum.")
		default:
			apps = append(apps, App{Platform: m[1], Version: m[2], Size: fi.Size(), SHA256: got, Source: "folder", v: v, path: path, fi: fi})
		}
	}
	return apps, problems
}

func readSums(dir string) (sums map[string]string, problems []string) {
	for _, name := range []string{sumsName, "SHA256SUMS"} {
		f, _, err := openPlain(filepath.Join(dir, name))
		if errors.Is(err, errNotPlain) {
			problems = append(problems, name+" is not a plain file, so it is not read.")
		}
		if err != nil {
			continue
		}
		b, err := io.ReadAll(io.LimitReader(f, maxSumsBytes))
		_ = f.Close()
		if err == nil {
			return parseSums(b), problems
		}
	}
	return nil, problems
}

// open opens the app's file, if it is still the one that was hashed.
func (a App) open() (*os.File, error) {
	f, fi, err := openPlain(a.path)
	if err != nil {
		return nil, err
	}
	if !unchanged(a.fi, fi) {
		_ = f.Close()
		return nil, fs.ErrNotExist
	}
	return f, nil
}

// FileName is the app's name as a release attaches it.
func (a App) FileName() string { return apkName(a.Platform, "v"+a.Version) }

// ModTime is the file's time.
func (a App) ModTime() time.Time { return a.fi.ModTime() }
