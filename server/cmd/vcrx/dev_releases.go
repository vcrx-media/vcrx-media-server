//go:build vcrxdev

package main

import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"net/http"
	"time"
)

// devReleases answers like GitHub for one invented VCRX release, so Settings,
// Updates can be tried without the internet. Its app files are not real apps.
// Its notes hold markup, which must be shown as text.
func devReleases(mux *http.ServeMux) {
	const repo, tag = "/vcrx-media/vcrx-media-server", "v9.9.9"
	files := map[string][]byte{}
	sums := ""
	assets := []map[string]string{{"name": "SHA256SUMS.txt", "state": "uploaded"}}
	for _, app := range []string{"tv", "phone"} {
		name := "vcrx-" + app + "-" + tag + ".apk"
		files[name] = []byte("not a real app: " + name)
		sums += fmt.Sprintf("%x  %s\n", sha256.Sum256(files[name]), name)
		assets = append(assets, map[string]string{"name": name, "state": "uploaded"})
	}
	files["SHA256SUMS.txt"] = []byte(sums)
	mux.HandleFunc("GET /repos"+repo+"/releases", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode([]map[string]any{{"tag_name": tag, "published_at": time.Date(2026, 10, 30, 12, 0, 0, 0, time.UTC),
			"body": "An invented release.\n\n- **New:** nothing.\n- <b>Markup</b> stays text.", "assets": assets}})
	})
	mux.HandleFunc("GET "+repo+"/releases/download/"+tag+"/{file}", func(w http.ResponseWriter, r *http.Request) {
		b, ok := files[r.PathValue("file")]
		if !ok {
			http.NotFound(w, r)
			return
		}
		_, _ = w.Write(b)
	})
}
