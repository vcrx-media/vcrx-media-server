package opensubtitles

import (
	"context"
	"io"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/podcasts"
)

type hops map[string]string

// RoundTrip answers a redirect for a URL in the map and 200 for any other.
func (h hops) RoundTrip(r *http.Request) (*http.Response, error) {
	res := &http.Response{StatusCode: http.StatusOK, Header: http.Header{}, Body: io.NopCloser(strings.NewReader("ok")), Request: r}
	if to := h[r.URL.String()]; to != "" {
		res.StatusCode = http.StatusFound
		res.Header.Set("Location", to)
	}
	return res, nil
}

// Every hop of a download link stays https and public. The transport is a
// stand-in, so only the redirect rule is under test.
func TestDownloadRedirectRule(t *testing.T) {
	const start = "https://files.example.com/a"
	for to, allowed := range map[string]bool{
		"https://cdn.example.net/a": true,
		"http://cdn.example.net/a":  false,
		"https://127.0.0.1/a":       false,
		"https://192.168.1.1/a":     false,
		"ftp://cdn.example.net/a":   false,
	} {
		client := (&Client{}).fileClient()
		client.Transport = hops{start: to}
		res, err := client.Get(start)
		if res != nil {
			_ = res.Body.Close()
		}
		switch {
		case allowed && (err != nil || res.Request.URL.String() != to):
			t.Errorf("redirect to %s: %v", to, err)
		case !allowed && !podcasts.Refused(err):
			t.Errorf("redirect to %s: err %v, want refused", to, err)
		}
	}
	// The address is checked again as it is dialled, whatever the URL said.
	// Client.Get does not run the redirect rule on the first URL.
	res, err := (&Client{}).fileClient().Get("http://127.0.0.1:1/a")
	if res != nil {
		_ = res.Body.Close()
	}
	if !podcasts.Refused(err) {
		t.Errorf("dialling loopback: err %v, want refused", err)
	}
}

// The first link passes the URL check too, not only its redirects, and the
// whole fetch is bounded in time.
func TestDownloadFirstLinkAndTimeout(t *testing.T) {
	for _, link := range []string{"https://user@files.example.invalid/a", "https://intranet/a"} {
		_, err := (&Client{}).fetch(context.Background(), link)
		if !podcasts.Refused(err) {
			t.Errorf("%s: err %v, want refused", link, err)
		}
	}
	if got := (&Client{}).fileClient().Timeout; got != 20*time.Second {
		t.Errorf("timeout %v, want 20s", got)
	}
}
