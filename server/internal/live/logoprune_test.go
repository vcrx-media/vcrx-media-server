package live

import (
	"context"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestPruneLogosKeepsTheOnesChannelsName(t *testing.T) {
	ctx := context.Background()
	s := &Store{DB: newDB(t)}
	r := &Refresher{Store: s, Log: quiet, LogoDir: t.TempDir(),
		Sources: []SourceSpec{{Name: "Free", Location: "/config/free.m3u"}}}
	if err := r.Register(ctx); err != nil {
		t.Fatal(err)
	}
	if err := s.Sync(ctx, r.ids["Free"], []Entry{{Name: "News", URL: "https://s.example/n.m3u8", Logo: "https://s.example/n.png"}}); err != nil {
		t.Fatal(err)
	}
	// Gone from the playlist, but still a channel.
	if _, err := s.DB.Exec(`UPDATE channels SET logo_file = 'named.png', gone = 1`); err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"named.png", "orphan.png", ".logo-1", "new.png"} {
		p := filepath.Join(r.LogoDir, name)
		if err := os.WriteFile(p, []byte("x"), 0o600); err != nil {
			t.Fatal(err)
		}
		if name != "new.png" {
			old := time.Now().Add(-48 * time.Hour)
			if err := os.Chtimes(p, old, old); err != nil {
				t.Fatal(err)
			}
		}
	}
	if err := r.PruneLogos(ctx); err != nil {
		t.Fatal(err)
	}
	for name, want := range map[string]bool{"named.png": true, "new.png": true, "orphan.png": false, ".logo-1": false} {
		if _, err := os.Stat(filepath.Join(r.LogoDir, name)); (err == nil) != want {
			t.Errorf("%s: kept %v, want %v", name, err == nil, want)
		}
	}
}
