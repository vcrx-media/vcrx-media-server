package main

import (
	"os"
	"path/filepath"
	"regexp"
	"testing"
)

// Each way to install VCRX says which it is, in a word installedBy knows. A
// clone runs the image, which says docker, so its compose file must say more.
func TestPackagingSaysHowItWasInstalled(t *testing.T) {
	setting := regexp.MustCompile(`(?m)^[^#\n]*VCRX_INSTALL[:=]\s*"?([a-z]+)`)
	for file, want := range map[string]string{
		"Dockerfile":                      "docker",
		"deploy/compose.yaml":             "clone",
		"packaging/synology/compose.yaml": "synology",
		"packaging/linux/vcrx.service":    "linux",
		"packaging/macos/vcrx.rb.in":      "homebrew",
	} {
		b, err := os.ReadFile(filepath.Join("..", "..", "..", filepath.FromSlash(file)))
		if err != nil {
			t.Fatal(err)
		}
		m := setting.FindSubmatch(b)
		if m == nil || string(m[1]) != want {
			t.Errorf("%s: VCRX_INSTALL is %q, want %q", file, m, want)
			continue
		}
		t.Setenv("VCRX_INSTALL", want)
		if got := installedBy(); got != want {
			t.Errorf("%s: installedBy() = %q, want %q", file, got, want)
		}
	}
}
