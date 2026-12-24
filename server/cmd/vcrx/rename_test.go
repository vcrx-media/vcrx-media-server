package main

import (
	"context"
	"io"
	"log/slog"
	"path/filepath"
	"testing"

	"github.com/pete-builds/vcrx-media-server/server/internal/admin"
	"github.com/pete-builds/vcrx-media-server/server/internal/config"
	"github.com/pete-builds/vcrx-media-server/server/internal/db"
	"github.com/pete-builds/vcrx-media-server/server/internal/overlay"
)

// Posters keep their overlays after Settings renames the library that
// vcrx.yaml lists them under.
func TestOverlaysFollowARenamedLibrary(t *testing.T) {
	ctx := context.Background()
	dir := t.TempDir()
	conn, err := db.Open(filepath.Join(dir, "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	if _, err := db.Migrate(ctx, conn, "", slog.New(slog.NewTextHandler(io.Discard, nil))); err != nil {
		t.Fatal(err)
	}
	adm := &admin.Admin{DB: conn, MediaRoots: []string{dir}}
	specs := []config.LibrarySpec{{Name: "TV", Kind: "show", Path: dir, Overlays: []overlay.Spec{{Type: "resolution"}}}}
	if err := adm.SyncConfigLibraries(ctx, specs); err != nil {
		t.Fatal(err)
	}
	libs, err := adm.Libraries(ctx)
	if err != nil || len(libs) != 1 {
		t.Fatalf("libraries = %+v, %v", libs, err)
	}
	if _, _, err := adm.RenameLibrary(ctx, libs[0].ID, "TV Shows"); err != nil {
		t.Fatal(err)
	}
	ov, n, err := overlays(ctx, adm, specs, conn)
	if err != nil || n != 1 || len(ov.Specs[libs[0].ID]) != 1 {
		t.Fatalf("overlays after rename: n=%d %v", n, err)
	}
}
