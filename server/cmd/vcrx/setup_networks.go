package main

import (
	"fmt"
	"net/netip"
)

// setupNetworks reads the trusted proxies and networks and warns about settings
// that do not work together.
func (s *server) setupNetworks() (err error) {
	cfg, log := s.cfg, s.log
	s.proxies, err = prefixes(cfg.TrustedProxies)
	if err != nil {
		return fmt.Errorf("trusted proxies: %w", err)
	}
	s.trustedNets, err = prefixes(cfg.TrustedNetworks)
	if err != nil {
		return fmt.Errorf("trusted networks: %w", err)
	}
	if len(cfg.AllowedHosts) > 0 && len(s.proxies) == 0 {
		log.Warn("allowed_hosts is set but trusted_proxies is empty: behind a reverse proxy every visitor is treated as unknown (no LAN rights, one shared sign-in limit) until the proxy's address is listed",
			"allowed_hosts", cfg.AllowedHosts)
	}
	switch {
	case cfg.AutoSignInUser != "" && len(s.trustedNets) == 0:
		log.Warn("auto_sign_in_user is set but trusted_networks is empty, so nobody is signed in without a password; list your LAN and Tailscale networks")
	case cfg.AutoSignInUser != "" && cfg.AutoSignInPicker:
		log.Info("trusted networks get the profile picker", "starts_on", cfg.AutoSignInUser, "networks", cfg.TrustedNetworks)
	case cfg.AutoSignInUser != "":
		log.Info("sign-in without a password is on for trusted networks", "user", cfg.AutoSignInUser, "networks", cfg.TrustedNetworks)
	}
	return nil
}

// prefixes parses CIDR ranges; a bare address becomes a single-address range.
func prefixes(list []string) ([]netip.Prefix, error) {
	var out []netip.Prefix
	for _, p := range list {
		pfx, err := netip.ParsePrefix(p)
		if err != nil {
			addr, aerr := netip.ParseAddr(p)
			if aerr != nil {
				return nil, fmt.Errorf("%q: %w", p, err)
			}
			pfx = netip.PrefixFrom(addr, addr.BitLen())
		}
		out = append(out, pfx.Masked())
	}
	return out, nil
}
