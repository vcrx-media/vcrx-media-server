package opensubtitles_test

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/pete-builds/vcrx-media-server/server/internal/opensubtitles"
	"github.com/pete-builds/vcrx-media-server/server/internal/opensubtitles/ostest"
	"github.com/pete-builds/vcrx-media-server/server/internal/podcasts"
)

// A download link is followed only through the shared address guard: a
// refusal is a LinkError (the quota is spent) that is not worth retrying.
func TestDownloadRedirectsPassTheAddressGuard(t *testing.T) {
	reached := false
	other := httptest.NewServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) { reached = true }))
	defer other.Close()
	for _, to := range []string{
		other.URL + "/x", // loopback, on a port that is not the stand-in's
		"http://192.168.1.1/x",
		"http://10.0.0.5/x",
		"http://[::1]:1/x",
	} {
		fake := ostest.New(t)
		fake.LinkRedirect = to
		_, err := fake.Client("viewer", "secret").Download(context.Background(), 8000002)
		var le *opensubtitles.LinkError
		if !errors.As(err, &le) || !podcasts.Refused(err) || le.Transient || errors.Is(err, opensubtitles.ErrUnavailable) {
			t.Errorf("redirect to %s: err %v", to, err)
		}
	}
	if reached {
		t.Error("a refused address was reached")
	}
}

// A 401 or 403 from /download after the login worked is about that download;
// from the search or the login it is about the account; a 404 is neither.
func TestWhatARefusalIsAbout(t *testing.T) {
	ctx := context.Background()
	for _, c := range []struct {
		name              string
		key, password     string
		status            int
		account, download bool
	}{
		{"wrong key", "stale", "secret", 0, true, false},
		{"wrong password", "fixture-api-key", "stale", 0, true, false},
		{"download 401", "fixture-api-key", "secret", 401, false, true},
		{"download 403", "fixture-api-key", "secret", 403, false, true},
		{"download 404", "fixture-api-key", "secret", 404, false, false},
	} {
		t.Run(c.name, func(t *testing.T) {
			fake := ostest.New(t)
			fake.DownloadStatus = c.status
			client := fake.Client("viewer", c.password)
			client.APIKey = c.key
			_, err := client.Download(ctx, 8000002)
			if err == nil || errors.Is(err, opensubtitles.ErrRefused) != c.account || errors.Is(err, opensubtitles.ErrDownloadRefused) != c.download {
				t.Fatalf("err %v: account %v, download %v", err, errors.Is(err, opensubtitles.ErrRefused), errors.Is(err, opensubtitles.ErrDownloadRefused))
			}
		})
	}
}
