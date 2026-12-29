package config

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// Update checks contact the internet, so they are off unless asked for.
func TestUpdatesConfig(t *testing.T) {
	dir := t.TempDir()
	t.Setenv("VCRX_CONFIG_DIR", dir)
	c, err := Load()
	if err != nil || c.Updates.Enabled || c.Updates.Prerelease || c.Updates.BaseURL != "" || len(c.Updates.AllowHosts) != 0 {
		t.Fatalf("defaults: %+v %v", c.Updates, err)
	}
	write := func(s string) {
		t.Helper()
		if err := os.WriteFile(filepath.Join(dir, "vcrx.yaml"), []byte(s), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	write("updates:\n  enabled: true\n  interval_hours: 48\n  prerelease: true\n")
	if c, err = Load(); err != nil || !c.Updates.Enabled || !c.Updates.Prerelease || c.Updates.IntervalHours != 48 {
		t.Fatalf("set: %+v %v", c.Updates, err)
	}
	t.Setenv("VCRX_UPDATES", "false")
	if c, err = Load(); err != nil || c.Updates.Enabled {
		t.Fatalf("the environment wins: %+v %v", c.Updates, err)
	}
	for bad, want := range map[string]string{
		"updates:\n  interval_hours: 721\n":          "interval_hours",
		"updates:\n  interval_hours: -1\n":           "interval_hours",
		"updates:\n  base_url: ftp://example.com\n":  "updates.base_url",
		"updates:\n  allow_hosts: [\"http://x/\"]\n": "updates.allow_hosts",
	} {
		write(bad)
		if _, err := Load(); err == nil || !strings.Contains(err.Error(), want) {
			t.Errorf("%q: %v, want an error naming %s", bad, err, want)
		}
	}
}

// The server deletes old downloads, so they must never sit in the admin's
// folder, also when one directory is both config and cache.
func TestUpdatesFoldersDiffer(t *testing.T) {
	c := Config{ConfigDir: "/data", CacheDir: "/data"}
	if c.UpdatesDir() == c.UpdatesCacheDir() {
		t.Fatalf("both are %s", c.UpdatesDir())
	}
}
