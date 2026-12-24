package playback

import (
	"testing"

	"github.com/pete-builds/vcrx-media-server/server/internal/catalog"
)

// Only a track inside a file the player has, in a format it reads, is its own
// to draw.
func TestDrawsItself(t *testing.T) {
	pgs := "hdmv_pgs_subtitle"
	reads := Capabilities{SubtitleCodecs: []string{pgs}}
	for _, c := range []struct {
		name     string
		kind     string
		external bool
		caps     Capabilities
		want     bool
	}{
		{"direct play", DirectPlay, false, reads, true},
		{"a sidecar, which no player is given", DirectPlay, true, reads, false},
		{"a remux, which drops the track", Remux, false, reads, false},
		{"a codec the player does not read", DirectPlay, false, Capabilities{}, false},
	} {
		if got := drawsItself(Decision{Kind: c.kind}, catalog.Track{Codec: &pgs, IsExternal: c.external}, c.caps); got != c.want {
			t.Errorf("%s: %v, want %v", c.name, got, c.want)
		}
	}
}
