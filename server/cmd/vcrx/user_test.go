package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestUserNeedsTheServersDatabase(t *testing.T) {
	dir := t.TempDir()
	t.Setenv("VCRX_CONFIG_DIR", dir)
	t.Setenv("VCRX_CONFIG_FILE", "")
	db := filepath.Join(dir, "vcrx.db")

	err := userCmd([]string{"list"})
	if err == nil || !strings.Contains(err.Error(), "no database at "+db) {
		t.Fatalf("without a database: %v", err)
	}
	if _, err := os.Stat(db); !os.IsNotExist(err) {
		t.Fatalf("a database was made: %v", err)
	}

	if err := migrateOnly(); err != nil {
		t.Fatal(err)
	}
	if err := userCmd([]string{"list"}); err != nil {
		t.Fatalf("with a database: %v", err)
	}
}
