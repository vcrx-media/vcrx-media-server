//go:build linux || darwin

package mdns

// pinReplies: this system reports the interface a packet came in on and
// sends a direct reply out of a named interface (IP_PKTINFO), so the
// responder may use both (#192).
const pinReplies = true
