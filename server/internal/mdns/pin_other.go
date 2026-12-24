//go:build !linux && !darwin

package mdns

// pinReplies: off here. x/net/ipv4 may report the arrival interface (FreeBSD's
// IP_RECVIF) without sending out of a named one, so a reply could leave by
// another link than the address it names. The subnet decides, as before #192.
const pinReplies = false
