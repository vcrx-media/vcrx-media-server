package main

import (
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"testing"

	"go.yaml.in/yaml/v3"

	"github.com/pete-builds/vcrx-media-server/server/api"
)

// The API document names every install the server can report, "" (not known)
// included, and no other. TestOpenAPIMatchesRoutes compares routes only.
func TestOpenAPIListsEveryInstall(t *testing.T) {
	var spec struct {
		Components struct {
			Schemas map[string]struct {
				Properties map[string]struct {
					Enum []string `yaml:"enum"`
				} `yaml:"properties"`
			} `yaml:"schemas"`
		} `yaml:"components"`
	}
	if err := yaml.Unmarshal(apispec.Spec, &spec); err != nil {
		t.Fatal(err)
	}
	got := spec.Components.Schemas["UpdatesStatus"].Properties["install"].Enum
	want := append([]string{""}, installs...)
	slices.Sort(got)
	slices.Sort(want)
	if !slices.Equal(got, want) {
		t.Errorf("openapi.yaml UpdatesStatus.install is %q, the server reports %q", got, want)
	}
}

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
