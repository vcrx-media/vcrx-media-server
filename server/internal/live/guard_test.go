package live

import (
	"context"
	"net/netip"
	"testing"
)

// Live TV's address checks (logos and guide art through PublicOnlyClient,
// streams through checkAddress) are the podcast guard's: the translation and
// special ranges that lead back into private space are refused too.
func TestLiveRefusesWhatThePodcastGuardRefuses(t *testing.T) {
	for _, s := range []string{
		"64:ff9b::c0a8:101", // NAT64 to 192.168.1.1
		"64:ff9b:1::1",
		"2002:c0a8:101::1", // 6to4 of 192.168.1.1
		"198.18.0.1",       // benchmarking
		"192.0.0.1",        // IETF protocol assignments
		"fec0::1",          // site-local
		"100.64.0.1", "10.0.0.5", "127.0.0.1", "169.254.169.254", "::1", "fe80::1",
	} {
		a := netip.MustParseAddr(s)
		if err := checkPublic(netip.AddrPortFrom(a, 80).String()); err == nil {
			t.Errorf("logo and art fetches dial %s", s)
		}
		if publicAddr(a) {
			t.Errorf("a stream host at %s counts as public", s)
		}
	}
	for _, s := range []string{"1.1.1.1", "2606:4700:4700::1111"} {
		a := netip.MustParseAddr(s)
		if err := checkPublic(netip.AddrPortFrom(a, 443).String()); err != nil || !publicAddr(a) {
			t.Errorf("%s refused: %v", s, err)
		}
	}
}

// A playlist counts as the admin's own network's only when its host is on a
// home network, never merely because it is not public: a NAT64, 6to4 or
// benchmarking host is refused as a stream host and is not a LAN either, so
// its streams may not name LAN addresses.
func TestLanPlaylistIsAPositiveTest(t *testing.T) {
	s := &Streams{}
	for host, want := range map[string]bool{
		"[64:ff9b::808:808]": false, "[2002:808:808::1]": false, "198.18.0.5": false, "8.8.8.8": false,
		"192.168.1.20": true, "127.0.0.1": true, "[fe80::1]": true, "100.101.102.103": true, "10.0.0.5": true,
	} {
		if got := s.lanPlaylist(context.Background(), "http://"+host+"/x.m3u"); got != want {
			t.Errorf("playlist from %s counts as LAN: %v, want %v", host, got, want)
		}
	}
}
