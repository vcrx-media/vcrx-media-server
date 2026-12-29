package updates

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"time"
	"unicode"

	"github.com/pete-builds/vcrx-media-server/server/internal/podcasts"
)

const (
	repo         = "vcrx-media/vcrx-media-server"
	apiBase      = "https://api.github.com"
	downloadBase = "https://github.com"

	// userAgent is all a check says about who asks: no version, no server id.
	userAgent = "VCRX"

	maxListBytes = 8 << 20
	maxSumsBytes = 64 << 10
	maxNotes     = 4000 // characters
	// maxAPK is far above today's 9 MB apps and still bounds what a release
	// (or a file in the updates folder) can make the server read.
	maxAPK = 150 << 20

	listTimeout = 30 * time.Second
	apkTimeout  = 10 * time.Minute
)

// problem is a failure said in words for the admin; err is for the log.
type problem struct {
	msg string
	err error
}

func (p *problem) Error() string {
	if p.err == nil {
		return p.msg
	}
	return p.msg + ": " + p.err.Error()
}
func (p *problem) Unwrap() error { return p.err }

// Release is one published release, as Settings and the apps show it.
type Release struct {
	Version     string `json:"version"`
	Prerelease  bool   `json:"prerelease"`
	PublishedAt int64  `json:"published_at"`
	URL         string `json:"url"`
	// Notes are plain text: whoever shows them must not read them as markup.
	Notes string `json:"notes"`

	assets map[string]bool
	v      version
}

func (r Release) tag() string { return "v" + r.Version }

type client struct {
	http          *http.Client
	api, download string
}

// newClient reads releases from GitHub, or from base when it is set
// (development and tests), through the podcasts guard. Over https it is never
// redirected to anything else.
func newClient(base string, g podcasts.Guard) *client {
	c := &client{http: g.Client(15 * time.Second), api: apiBase, download: downloadBase}
	if base != "" {
		c.api = strings.TrimRight(base, "/")
		c.download = c.api
	}
	secure := strings.HasPrefix(c.api, "https://")
	guarded := c.http.CheckRedirect
	c.http.CheckRedirect = func(req *http.Request, via []*http.Request) error {
		if secure && req.URL.Scheme != "https" {
			return fmt.Errorf("%w: a redirect away from https", podcasts.ErrRefused)
		}
		return guarded(req, via)
	}
	return c
}

func (c *client) get(ctx context.Context, u, accept string) (*http.Response, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", userAgent)
	if accept != "" {
		req.Header.Set("Accept", accept)
	}
	resp, err := c.http.Do(req)
	if err != nil {
		return nil, &problem{"GitHub could not be reached.", err}
	}
	if resp.StatusCode == http.StatusOK {
		return resp, nil
	}
	_ = resp.Body.Close()
	if resp.StatusCode == http.StatusForbidden || resp.StatusCode == http.StatusTooManyRequests {
		return nil, &problem{"GitHub is not answering this network for now: too many requests. It is asked again later.", fmt.Errorf("status %d", resp.StatusCode)}
	}
	return nil, &problem{fmt.Sprintf("GitHub answered with an error (%d).", resp.StatusCode), nil}
}

// read fetches a small document whole, refusing one over limit.
func (c *client) read(ctx context.Context, u, accept string, limit int64) ([]byte, error) {
	ctx, cancel := context.WithTimeout(ctx, listTimeout)
	defer cancel()
	resp, err := c.get(ctx, u, accept)
	if err != nil {
		return nil, err
	}
	defer func() { _ = resp.Body.Close() }()
	b, err := io.ReadAll(io.LimitReader(resp.Body, limit+1))
	if err != nil {
		return nil, &problem{"GitHub's answer was cut short.", err}
	}
	if int64(len(b)) > limit {
		return nil, &problem{"GitHub's answer was too large to read.", nil}
	}
	return b, nil
}

// releases lists the published releases of the channel, newest version first.
func (c *client) releases(ctx context.Context, prerelease bool) ([]Release, error) {
	b, err := c.read(ctx, c.api+"/repos/"+repo+"/releases?per_page=20", "application/vnd.github+json", maxListBytes)
	if err != nil {
		return nil, err
	}
	var in []struct {
		Tag         string    `json:"tag_name"`
		Draft       bool      `json:"draft"`
		Prerelease  bool      `json:"prerelease"`
		PublishedAt time.Time `json:"published_at"`
		Body        string    `json:"body"`
		Assets      []struct {
			Name  string `json:"name"`
			State string `json:"state"`
		} `json:"assets"`
	}
	if err := json.Unmarshal(b, &in); err != nil {
		return nil, &problem{"GitHub's answer could not be read.", err}
	}
	var out []Release
	for _, r := range in {
		v, ok := parseVersion(r.Tag)
		pre := r.Prerelease || v.pre != ""
		if !ok || !strings.HasPrefix(r.Tag, "v") || r.Draft || (pre && !prerelease) {
			continue
		}
		rel := Release{Version: r.Tag[1:], Prerelease: pre, PublishedAt: r.PublishedAt.UnixMilli(),
			URL: downloadBase + "/" + repo + "/releases/tag/" + url.PathEscape(r.Tag), Notes: plainNotes(r.Body), assets: map[string]bool{}, v: v}
		for _, a := range r.Assets {
			if a.State == "uploaded" {
				rel.assets[a.Name] = true
			}
		}
		out = append(out, rel)
	}
	slices.SortStableFunc(out, func(a, b Release) int { return b.v.compare(a.v) })
	return out, nil
}

// assetURL is built from the tag and the file's name, so an answer cannot
// name another place to download from.
func (c *client) assetURL(tag, name string) string {
	return c.download + "/" + repo + "/releases/download/" + url.PathEscape(tag) + "/" + url.PathEscape(name)
}

// apk downloads one app into dst, which exists afterwards only if its
// SHA-256 is want.
func (c *client) apk(ctx context.Context, tag, name, dst, want string) error {
	ctx, cancel := context.WithTimeout(ctx, apkTimeout)
	defer cancel()
	resp, err := c.get(ctx, c.assetURL(tag, name), "")
	if err != nil {
		return err
	}
	defer func() { _ = resp.Body.Close() }()
	if resp.ContentLength > maxAPK {
		return &problem{name + " is too large to be a VCRX app.", nil}
	}
	const noRoom = "The server could not save the download. Check the free space in its cache folder."
	f, err := os.CreateTemp(filepath.Dir(dst), "*.part")
	if err != nil {
		return &problem{noRoom, err}
	}
	defer func() { _ = os.Remove(f.Name()) }() // gone already when renamed
	defer func() { _ = f.Close() }()
	h := sha256.New()
	disk := &diskWriter{w: f}
	n, err := io.Copy(io.MultiWriter(disk, h), io.LimitReader(resp.Body, maxAPK+1))
	switch {
	case disk.err != nil:
		return &problem{noRoom, disk.err}
	case err != nil:
		return &problem{"The download of " + name + " was cut short.", err}
	case n > maxAPK:
		return &problem{name + " is too large to be a VCRX app.", nil}
	case hex.EncodeToString(h.Sum(nil)) != want:
		return &problem{name + " does not match its checksum, so it is not offered.", nil}
	}
	if err := f.Sync(); err != nil {
		return &problem{noRoom, err}
	}
	if err := os.Rename(f.Name(), dst); err != nil {
		return &problem{noRoom, err}
	}
	return nil
}

// diskWriter remembers a write failure, to tell a full disk from a cut line.
type diskWriter struct {
	w   io.Writer
	err error
}

func (d *diskWriter) Write(p []byte) (int, error) {
	n, err := d.w.Write(p)
	d.err = err
	return n, err
}

// parseSums reads a SHA256SUMS file. A name listed twice with two different
// sums is left out: neither can be believed.
func parseSums(b []byte) map[string]string {
	sums, bad := map[string]string{}, map[string]bool{}
	for line := range strings.Lines(string(b)) {
		sum, name, ok := strings.Cut(strings.TrimSpace(line), " ")
		name = strings.TrimPrefix(strings.TrimSpace(name), "*")
		sum = strings.ToLower(sum)
		if raw, err := hex.DecodeString(sum); !ok || err != nil || len(raw) != sha256.Size || name == "" {
			continue
		}
		if old, seen := sums[name]; seen && old != sum {
			bad[name] = true
		}
		sums[name] = sum
	}
	for name := range bad {
		delete(sums, name)
	}
	return sums
}

// plainNotes bounds a release's text and drops control and formatting
// characters (terminal codes, right-to-left overrides) from it.
func plainNotes(s string) string {
	s = strings.ReplaceAll(s, "\r\n", "\n")
	s = strings.TrimSpace(strings.Map(func(r rune) rune {
		if r == '\n' || unicode.IsPrint(r) {
			return r
		}
		if unicode.IsSpace(r) {
			return ' '
		}
		return -1
	}, s))
	if r := []rune(s); len(r) > maxNotes {
		return strings.TrimSpace(string(r[:maxNotes])) + "…"
	}
	return s
}

// words is what an admin is told about err.
func words(err error) string {
	var p *problem
	if errors.As(err, &p) {
		return p.msg
	}
	return "The check failed. The server's log says why."
}
