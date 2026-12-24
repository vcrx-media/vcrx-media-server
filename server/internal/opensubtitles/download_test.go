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
