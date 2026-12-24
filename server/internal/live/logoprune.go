package live

import (
	"context"
	"io/fs"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/rendercache"
)

// logoGrace keeps a file just written, which its channel may not name yet.
const logoGrace = 24 * time.Hour

// PruneLogos deletes cached logos no channel names any more. A channel gone
// from its playlist is still a channel, and keeps its logo.
func (r *Refresher) PruneLogos(ctx context.Context) error {
	if r.LogoDir == "" {
		return nil
	}
	rows, err := r.Store.DB.QueryContext(ctx, `SELECT logo_file FROM channels WHERE logo_file IS NOT NULL`)
	if err != nil {
		return err
	}
	defer func() { _ = rows.Close() }()
	used := map[string]bool{}
	for rows.Next() {
		var name string
		if err := rows.Scan(&name); err != nil {
			return err
		}
		used[name] = true
	}
	if err := rows.Err(); err != nil {
		return err
	}
	_, err = rendercache.Sweep(r.LogoDir, func(fi fs.FileInfo) bool {
		return !used[fi.Name()] && time.Since(fi.ModTime()) >= logoGrace
	})
	return err
}
