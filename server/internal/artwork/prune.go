package artwork

import (
	"context"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/rendercache"
)

// oldName is a copy, or its failure marker, named as before copies carried a
// version. Nothing serves one now.
var oldName = regexp.MustCompile(`^(poster|backdrop|thumb)-[0-9a-f]{16}\.jpg(\.fail)?$`)

// Prune deletes the copies of titles no longer in the database, and what no
// request can be served from. A title still in the database keeps its copies,
// whether or not its share can be read.
func (s *Service) Prune(ctx context.Context) error {
	// Listed before the titles are read: a title is stored before anything is
	// drawn for it, so no folder listed here is newer than the list of titles.
	entries, err := os.ReadDir(s.CacheDir)
	if errors.Is(err, fs.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	rows, err := s.DB.QueryContext(ctx, `SELECT id FROM items`)
	if err != nil {
		return err
	}
	defer func() { _ = rows.Close() }()
	items := map[int64]bool{}
	for rows.Next() {
		var id int64
		if err := rows.Scan(&id); err != nil {
			return err
		}
		items[id] = true
	}
	if err := rows.Err(); err != nil {
		return err
	}
	for _, e := range entries {
		// Other folders here (music and audiobook covers) are not titles.
		id, err := strconv.ParseInt(e.Name(), 10, 64)
		if err != nil || !e.IsDir() {
			continue
		}
		dir := filepath.Join(s.CacheDir, e.Name())
		if !items[id] {
			if err := os.RemoveAll(dir); err != nil {
				return err
			}
			continue
		}
		if _, err := rendercache.Sweep(dir, unused); err != nil {
			return err
		}
	}
	return nil
}

// unused picks old-style names, half-written files left by a stop, and failure
// markers past their day.
func unused(fi fs.FileInfo) bool {
	name, age := fi.Name(), time.Since(fi.ModTime())
	switch {
	case oldName.MatchString(name):
		return true
	case strings.HasPrefix(name, ".art-"), strings.HasSuffix(name, ".tmp.jpg"):
		return age > time.Hour
	}
	return strings.HasSuffix(name, ".fail") && age > 24*time.Hour
}
