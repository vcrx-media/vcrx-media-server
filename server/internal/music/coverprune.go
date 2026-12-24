package music

import (
	"context"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/rendercache"
)

// coverVariant is the folder of one picture's copies at one width.
func coverVariant(root, rel string, width int) string {
	return rendercache.Hash(fmt.Sprintf("%s|%s|%d", root, rel, width))
}

var (
	variantName = regexp.MustCompile(`^[0-9a-f]{16}$`)
	// oldCoverName is a copy named as before variants had folders.
	oldCoverName = regexp.MustCompile(`^[0-9a-f]{32}\.jpg$`)
)

// Prune deletes the copies of pictures no album, artist or audiobook names,
// and half-written files left by a stop. A picture still named keeps its
// copies, whether or not its share can be read.
func (c *Covers) Prune(ctx context.Context) error {
	// Listed before the names are read, so nothing listed is newer than them.
	entries, err := os.ReadDir(c.CacheDir)
	if errors.Is(err, fs.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	rows, err := c.Catalog.DB.QueryContext(ctx, `
		SELECT l.root_path, x.cover_path FROM music_albums x JOIN libraries l ON l.id = x.library_id WHERE x.cover_path IS NOT NULL
		UNION SELECT l.root_path, x.image_path FROM music_artists x JOIN libraries l ON l.id = x.library_id WHERE x.image_path IS NOT NULL
		UNION SELECT l.root_path, x.cover_path FROM audiobook_books x JOIN libraries l ON l.id = x.library_id WHERE x.cover_path IS NOT NULL`)
	if err != nil {
		return err
	}
	defer func() { _ = rows.Close() }()
	live := map[string]bool{}
	for rows.Next() {
		var root, path string
		if err := rows.Scan(&root, &path); err != nil {
			return err
		}
		for _, w := range coverWidths {
			live[coverVariant(root, cleanRel(path), w)] = true
		}
	}
	if err := rows.Err(); err != nil {
		return err
	}
	for _, e := range entries {
		if e.IsDir() && variantName.MatchString(e.Name()) && !live[e.Name()] {
			if err := os.RemoveAll(filepath.Join(c.CacheDir, e.Name())); err != nil {
				return err
			}
		}
	}
	_, err = rendercache.Sweep(c.CacheDir, func(fi fs.FileInfo) bool {
		return oldCoverName.MatchString(fi.Name()) ||
			(strings.HasPrefix(fi.Name(), "cover-") && time.Since(fi.ModTime()) > time.Hour)
	})
	return err
}
