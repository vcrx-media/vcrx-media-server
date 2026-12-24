package mdns

import (
	"bytes"
	"context"
	"errors"
	"io"
	"log/slog"
	"net"
	"net/netip"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/pete-builds/vcrx-media-server/server/internal/db"
	"github.com/pete-builds/vcrx-media-server/server/internal/lan"
)

func discard() *slog.Logger { return slog.New(slog.NewTextHandler(io.Discard, nil)) }

func openDB(t *testing.T) *Service {
	t.Helper()
	conn, err := db.Open(filepath.Join(t.TempDir(), "vcrx.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = conn.Close() })
	if _, err := db.Migrate(context.Background(), conn, "", discard()); err != nil {
		t.Fatal(err)
	}
	return New(Options{DB: conn, Log: discard(), ServerName: "Den", ServerID: testID, Version: "1.2.3", Port: 3750, Default: true})
}

// Two home interfaces on documentation ranges.
var (
	eth0 = lan.Iface{Name: "eth0", Index: 2, Addr: netip.MustParseAddr("192.0.2.10"), Prefix: netip.MustParsePrefix("192.0.2.0/24")}
	eth1 = lan.Iface{Name: "eth1", Index: 3, Addr: netip.MustParseAddr("198.51.100.10"), Prefix: netip.MustParsePrefix("198.51.100.0/24")}
)

// testResponder is a responder with no socket, for decide.
func testResponder(t *testing.T) *responder {
	t.Helper()
	s := openDB(t)
	return &responder{svc: s, ad: newAdvert("Den", testID, "1.2.3", 3750), ifaces: []lan.Iface{eth0, eth1},
		group: groupAddr, lastMcast: map[string]time.Time{}}
}

func ap(s string) netip.AddrPort { return netip.MustParseAddrPort(s) }

func TestDecideWhereRepliesGo(t *testing.T) {
	t.Parallel()
	r := testResponder(t)
	now := time.Unix(1000, 0)
	browse := buildQuery(0, q(serviceName, typePTR))

	// A browse from a device on eth0 is multicast out of eth0, naming
	// eth0's address; one on eth1 out of eth1, with eth1's.
	for _, c := range []struct {
		from string
		via  lan.Iface
	}{{"192.0.2.50:5353", eth0}, {"198.51.100.7:5353", eth1}} {
		rp, ok := r.decide(browse, ap(c.from), 0, now)
		if !ok || rp.to != groupAddr || rp.via != c.via.Addr {
			t.Fatalf("from %s: %+v %v", c.from, rp, ok)
		}
		_, _, answers, extra := parseResponse(t, rp.b)
		a := extra[len(extra)-1]
		if answers[0].rtype != typePTR || a.rtype != typeA || netip.AddrFrom4([4]byte(a.data)) != c.via.Addr {
			t.Fatalf("from %s: answers %v extra %v, A %v", c.from, types(answers), types(extra), a.data)
		}
	}

	// Nobody outside the home subnets is answered, nor the subnet's own or
	// broadcast address, loopback, Tailscale, or a port of 0.
	for _, from := range []string{"203.0.113.5:5353", "192.0.2.0:5353", "192.0.2.255:5353", "127.0.0.1:5353",
		"100.64.0.1:5353", "10.9.9.9:5353", "192.0.2.50:0", "[2001:db8::1]:5353"} {
		if rp, ok := r.decide(browse, ap(from), 0, now.Add(time.Hour)); ok {
			t.Errorf("from %s: answered %+v", from, rp)
		}
	}

	// A legacy unicast query (any port but 5353) gets a unicast reply to
	// the asker, with its id and question back and short TTLs.
	legacy := buildQuery(0xbeef, q(newAdvert("Den", testID, "1.2.3", 3750).instance, typeSRV))
	rp, ok := r.decide(legacy, ap("192.0.2.50:40000"), 0, now)
	if !ok || rp.to != ap("192.0.2.50:40000") || rp.via.IsValid() {
		t.Fatalf("legacy: %+v %v", rp, ok)
	}
	id, qs, answers, extra := parseResponse(t, rp.b)
	if id != 0xbeef || len(qs) != 1 || qs[0].qtype != typeSRV || answers[0].rtype != typeSRV || answers[0].ttl > 10 ||
		answers[0].class != classIN || extra[0].rtype != typeA {
		t.Fatalf("legacy reply: id %x qs %+v answers %+v", id, qs, answers)
	}
	// Even from outside the subnet, a legacy query gets nothing.
	if _, ok := r.decide(legacy, ap("203.0.113.5:40000"), 0, now); ok {
		t.Fatal("legacy query from outside the subnet answered")
	}

	// QU from port 5353: unicast to the asker, with normal TTLs.
	quq := q(serviceName, typePTR)
	quq.unicast = true
	rp, ok = r.decide(buildQuery(0, quq), ap("198.51.100.7:5353"), 0, now)
	if !ok || rp.to != ap("198.51.100.7:5353") || rp.via.IsValid() {
		t.Fatalf("QU: %+v %v", rp, ok)
	}
	if id, qs, answers, _ := parseResponse(t, rp.b); id != 0 || len(qs) != 0 || answers[0].ttl != otherTTL {
		t.Fatalf("QU reply: id %d qs %v answers %+v", id, qs, answers)
	}

	// Junk and questions about other names get nothing.
	for what, b := range map[string][]byte{
		"junk":              []byte("M-SEARCH * HTTP/1.1\r\n\r\n"),
		"a response":        append([]byte{0, 0, 0x84, 0}, browse[4:]...),
		"another service":   buildQuery(0, q(name{"_http", "_tcp", "local"}, typePTR)),
		"a truncated query": browse[:len(browse)-2],
	} {
		if rp, ok := r.decide(b, ap("192.0.2.51:5353"), 0, now.Add(time.Hour)); ok {
			t.Errorf("%s: answered %+v", what, rp)
		}
	}
}

// The same records are multicast at most once a second on an interface,
// whoever asks; other interfaces and other records are not held back.
func TestDecideMulticastOncePerSecond(t *testing.T) {
	t.Parallel()
	r := testResponder(t)
	now := time.Unix(1000, 0)
	browse := buildQuery(0, q(serviceName, typePTR))
	if _, ok := r.decide(browse, ap("192.0.2.50:5353"), 0, now); !ok {
		t.Fatal("first browse not answered")
	}
	if _, ok := r.decide(browse, ap("192.0.2.51:5353"), 0, now.Add(500*time.Millisecond)); ok {
		t.Fatal("the same answer multicast twice inside a second")
	}
	if _, ok := r.decide(browse, ap("198.51.100.7:5353"), 0, now.Add(500*time.Millisecond)); !ok {
		t.Fatal("eth1 held back by eth0's answer")
	}
	if _, ok := r.decide(buildQuery(0, q(r.ad.host, typeA)), ap("192.0.2.51:5353"), 0, now.Add(500*time.Millisecond)); !ok {
		t.Fatal("a different question held back")
	}
	if _, ok := r.decide(browse, ap("192.0.2.51:5353"), 0, now.Add(1100*time.Millisecond)); !ok {
		t.Fatal("not answered again after a second")
	}
	// The control: with the gap rule off, the second browse is answered.
	r2 := testResponder(t)
	r2.decide(browse, ap("192.0.2.50:5353"), 0, now)
	r2.lastMcast = map[string]time.Time{}
	if _, ok := r2.decide(browse, ap("192.0.2.51:5353"), 0, now.Add(500*time.Millisecond)); !ok {
		t.Fatal("control: a fresh responder held the browse back")
	}
}

// A flood of unicast queries from one device gets its burst and then
// nothing; questions it does not answer spend no tokens.
func TestDecideRateLimit(t *testing.T) {
	t.Parallel()
	r := testResponder(t)
	now := time.Unix(1000, 0)
	r.svc.limit.SetClock(func() time.Time { return now })
	other := buildQuery(0, q(name{"_http", "_tcp", "local"}, typePTR))
	for range 100 {
		r.decide(other, ap("192.0.2.50:40000"), 0, now)
	}
	legacy := buildQuery(1, q(r.ad.host, typeA))
	got := 0
	for range 100 {
		if _, ok := r.decide(legacy, ap("192.0.2.50:40000"), 0, now); ok {
			got++
		}
	}
	if got != int(rates.PerSourceBurst) {
		t.Fatalf("100 queries got %d replies, want the burst %v", got, rates.PerSourceBurst)
	}
	if _, ok := r.decide(legacy, ap("192.0.2.60:40000"), 0, now); !ok {
		t.Fatal("another device starved by the first one's flood")
	}
}

// listener is a UDP socket on loopback standing in for the multicast group.
func listener(t *testing.T) *net.UDPConn {
	t.Helper()
	c, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = c.Close() })
	return c
}

// read returns the records of the next packet, or nil after wait.
func read(t *testing.T, c *net.UDPConn, wait time.Duration) []rr {
	t.Helper()
	buf := make([]byte, maxPacket)
	_ = c.SetReadDeadline(time.Now().Add(wait))
	n, _, err := c.ReadFromUDP(buf)
	if err != nil {
		return nil
	}
	_, _, answers, extra := parseResponse(t, buf[:n])
	return append(answers, extra...)
}

// live is a Service on real loopback sockets: it binds 127.0.0.1 on a free
// port, and "multicast" goes to a test socket.
func live(t *testing.T, def bool) (*Service, *net.UDPConn) {
	t.Helper()
	s := openDB(t)
	s.opt.Default = def
	group := listener(t)
	s.listenAddr = "127.0.0.1:0"
	s.joinGroup = false
	s.allowLoopback = true
	s.group = group.LocalAddr().(*net.UDPAddr).AddrPort()
	s.announceGap = 50 * time.Millisecond
	lo := loopback(t)
	s.pick = func() ([]lan.Iface, error) { return []lan.Iface{lo}, nil }
	t.Cleanup(s.Stop)
	return s, group
}

// loopback is 127.0.0.1 on the host's loopback interface, with its real
// index: a query read off a real socket names that interface (#192).
func loopback(t *testing.T) lan.Iface {
	t.Helper()
	ifs, err := net.Interfaces()
	if err != nil {
		t.Fatal(err)
	}
	for _, ifi := range ifs {
		if ifi.Flags&net.FlagLoopback != 0 {
			return lan.Iface{Name: ifi.Name, Index: ifi.Index, Addr: netip.MustParseAddr("127.0.0.1"), Prefix: netip.MustParsePrefix("127.0.0.0/8")}
		}
	}
	t.Skip("no loopback interface")
	return lan.Iface{}
}

func (s *Service) addr() netip.AddrPort {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.run == nil {
		return netip.AddrPort{}
	}
	return s.run.conn.LocalAddr().(*net.UDPAddr).AddrPort()
}

// ask sends a legacy query for the host's A record and returns the reply's
// records, or nil.
func ask(t *testing.T, to netip.AddrPort) []rr {
	t.Helper()
	c := listener(t)
	b := buildQuery(9, q(newAdvert("Den", testID, "1.2.3", 3750).host, typeA))
	if _, err := c.WriteToUDPAddrPort(b, to); err != nil {
		t.Fatal(err)
	}
	return read(t, c, 500*time.Millisecond)
}

// The admin switch applies at once: on announces, off says goodbye and stops
// answering, on again comes back, and the choice is kept.
func TestRuntimeSwitch(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	s, group := live(t, true)
	if err := s.Start(ctx); err != nil {
		t.Fatal(err)
	}
	// Two announcements, each every record with real TTLs.
	for i := range 2 {
		rs := read(t, group, 2*time.Second)
		if !slices.Equal(types(rs), []uint16{typePTR, typeSRV, typeTXT, typeA}) || rs[0].ttl != otherTTL {
			t.Fatalf("announcement %d: %v", i+1, rs)
		}
	}
	addr := s.addr()
	if rs := ask(t, addr); len(rs) != 1 || rs[0].rtype != typeA || netip.AddrFrom4([4]byte(rs[0].data)) != netip.MustParseAddr("127.0.0.1") {
		t.Fatalf("query while on: %v", rs)
	}
	st, _ := s.Status(ctx)
	if !st.Enabled || !st.Running || st.Chosen || !st.Default || st.Instance != "Den (012345)" || st.Host != "vcrx-0123456789ab.local" ||
		st.ServiceType != "_vcrx._tcp" || st.Port != 3750 || st.MDNSPort != 5353 || len(st.Interfaces) != 1 {
		t.Fatalf("status on: %+v", st)
	}

	if err := s.Save(ctx, false); err != nil {
		t.Fatal(err)
	}
	if rs := read(t, group, time.Second); len(rs) != 4 || rs[0].ttl != 0 || rs[3].ttl != 0 {
		t.Fatalf("goodbye: %v", rs)
	}
	if rs := ask(t, addr); rs != nil {
		t.Fatalf("answered while off: %v", rs)
	}
	if st, _ := s.Status(ctx); st.Enabled || st.Running || !st.Chosen {
		t.Fatalf("status off: %+v", st)
	}
	// The choice outlives a restart, over the default.
	again := New(Options{DB: s.opt.DB, Log: discard(), ServerName: "Den", ServerID: testID, Port: 3750, Default: true})
	if on, chosen, err := again.load(ctx); err != nil || on || !chosen {
		t.Fatalf("after a restart: on %v chosen %v %v", on, chosen, err)
	}

	if err := s.Save(ctx, true); err != nil {
		t.Fatal(err)
	}
	if rs := read(t, group, time.Second); len(rs) != 4 || rs[0].ttl != otherTTL {
		t.Fatalf("announcement after turning on again: %v", rs)
	}
	if rs := ask(t, s.addr()); len(rs) != 1 {
		t.Fatalf("query after turning on again: %v", rs)
	}
}

// Off by default (mdns.enabled: false) and never chosen: Start leaves it off.
func TestDefaultOff(t *testing.T) {
	t.Parallel()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	s, group := live(t, false)
	if err := s.Start(ctx); err != nil {
		t.Fatal(err)
	}
	if rs := read(t, group, 200*time.Millisecond); rs != nil {
		t.Fatalf("announced while off: %v", rs)
	}
	if st, _ := s.Status(ctx); st.Enabled || st.Running || st.Chosen || st.Default {
		t.Fatalf("status: %+v", st)
	}
}

// UDP 5353 held by a program that does not share it: turning on fails, says
// why, keeps nothing, and leaves it off.
func TestSocketHeld(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	held := listener(t) // no address reuse
	s, _ := live(t, false)
	s.listenAddr = held.LocalAddr().String()
	err := s.Save(ctx, true)
	var ue *UnavailableError
	if !errors.As(err, &ue) || !strings.Contains(ue.Msg, "held by another program") {
		t.Fatalf("save: %v", err)
	}
	st, _ := s.Status(ctx)
	if st.Running || st.Chosen || !strings.Contains(st.Error, "held by another program") {
		t.Fatalf("status: %+v", st)
	}
	// The control: a socket that shares the port does not block it.
	shared, err := lan.ListenUDP("127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = shared.Close() }()
	s.listenAddr = shared.LocalAddr().String()
	if err := s.Save(ctx, true); err != nil {
		t.Fatalf("sharing with a socket that allows it: %v", err)
	}
}

// The main server's bind address narrows where it is advertised.
func TestBindNarrowsInterfaces(t *testing.T) {
	t.Parallel()
	s := openDB(t)
	s.pick = func() ([]lan.Iface, error) { return []lan.Iface{eth0, eth1}, nil }
	for bind, want := range map[string][]lan.Iface{
		"": {eth0, eth1}, "0.0.0.0": {eth0, eth1}, "::": {eth0, eth1}, "media.example": {eth0, eth1},
		"198.51.100.10": {eth1},
	} {
		s.opt.Bind = bind
		got, err := s.ifaces()
		if err != nil || !lan.SameIfaces(got, want) {
			t.Errorf("bind %q: %v %v, want %v", bind, got, err, want)
		}
	}
	for bind, why := range map[string]string{"127.0.0.1": "no other device", "192.0.2.99": "not on a home network"} {
		s.opt.Bind = bind
		if got, err := s.ifaces(); err == nil || !strings.Contains(err.Error(), why) {
			t.Errorf("bind %q: %v %v, want an error saying %q", bind, got, err, why)
		}
	}
	// No home interface at all: Status says so.
	s.opt.Bind = ""
	s.pick = func() ([]lan.Iface, error) { return lan.Pick(nil, nil, "x", "mdns.interfaces") }
	if st, _ := s.Status(context.Background()); len(st.Interfaces) != 0 || !strings.Contains(st.InterfacesError, "mdns.interfaces") {
		t.Fatalf("status with no interface: %+v", st)
	}
	if err := s.Save(context.Background(), true); err == nil {
		t.Fatal("turned on with no interface")
	}
}

// #192: another host answering for this server's own instance name (a copy
// restored from the same backup shares the id) is noted, shown in Status,
// and never answered. An answer for another name is ignored.
func TestAnotherHostClaimingOurNameIsAClash(t *testing.T) {
	t.Parallel()
	r := testResponder(t)
	now := time.Now()
	ours := message{answers: []record{r.ad.srv(120), r.ad.txtRecord(120)}}.encode(false)
	other := newAdvert("Den", "ffffffffffffffffffffffffffffffff", "1.2.3", 3750)
	theirs := message{answers: []record{other.srv(120)}}.encode(false)

	if _, ok := r.decide(theirs, ap("192.0.2.60:5353"), 0, now); ok {
		t.Fatal("answered a response")
	}
	st, err := r.svc.Status(context.Background())
	if err != nil || st.Clash != "" {
		t.Fatalf("another name: clash %q, %v; want none", st.Clash, err)
	}
	// Its own announcement, heard back through multicast loopback: no clash.
	if _, ok := r.decide(ours, ap("192.0.2.10:5353"), 0, now); ok {
		t.Fatal("answered a response")
	}
	if st, _ := r.svc.Status(context.Background()); st.Clash != "" {
		t.Fatalf("its own announcement made a clash: %q", st.Clash)
	}
	if _, ok := r.decide(ours, ap("192.0.2.60:5353"), 0, now); ok {
		t.Fatal("answered a response")
	}
	st, err = r.svc.Status(context.Background())
	if err != nil || !strings.Contains(st.Clash, "192.0.2.60") {
		t.Fatalf("our name from another host: clash %q, %v", st.Clash, err)
	}
	// A truncated packet claims nothing and does not panic.
	for i := range len(ours) {
		if claimsName(ours[:i], r.ad.instance) {
			t.Fatalf("a packet cut at %d bytes claimed the name", i)
		}
	}
}

// #192: with two home interfaces on overlapping subnets, the asker's address
// cannot say which one it is on; the interface the query came in on does.
// The reply names that interface's address and leaves by it.
func TestDecideRepliesOnTheArrivalInterface(t *testing.T) {
	t.Parallel()
	wlan := lan.Iface{Name: "wlan0", Index: 4, Addr: netip.MustParseAddr("192.0.2.20"), Prefix: netip.MustParsePrefix("192.0.2.0/24")}
	r := testResponder(t)
	r.ifaces = []lan.Iface{eth0, wlan}
	now := time.Unix(1000, 0)
	browse := buildQuery(0, q(serviceName, typePTR))

	// A multicast browse that came in on wlan0 goes out of wlan0, naming
	// wlan0's address, though eth0 holds the same subnet and comes first.
	rp, ok := r.decide(browse, ap("192.0.2.50:5353"), wlan.Index, now)
	if !ok || rp.via != wlan.Addr {
		t.Fatalf("browse on wlan0: %+v %v; want it sent out of wlan0", rp, ok)
	}
	if _, _, _, extra := parseResponse(t, rp.b); netip.AddrFrom4([4]byte(extra[len(extra)-1].data)) != wlan.Addr {
		t.Fatalf("browse on wlan0: A record %v, want wlan0's address", extra[len(extra)-1].data)
	}

	// A legacy query on wlan0: a direct reply out of wlan0, naming its address.
	legacy := buildQuery(7, q(r.ad.host, typeA))
	rp, ok = r.decide(legacy, ap("192.0.2.51:40000"), wlan.Index, now)
	if !ok || rp.out != wlan.Index || rp.via.IsValid() {
		t.Fatalf("legacy on wlan0: %+v %v; want a direct reply out of interface %d", rp, ok, wlan.Index)
	}
	if _, _, answers, _ := parseResponse(t, rp.b); netip.AddrFrom4([4]byte(answers[0].data)) != wlan.Addr {
		t.Fatalf("legacy on wlan0: A record %v, want wlan0's address", answers[0].data)
	}

	// From outside the arrival interface's subnets: not answered, even
	// though another home interface holds that address.
	r.ifaces = []lan.Iface{eth0, eth1}
	if rp, ok := r.decide(legacy, ap("198.51.100.7:40000"), eth0.Index, now); ok {
		t.Errorf("eth1's subnet asking on eth0: answered %+v", rp)
	}

	// An interface this responder does not run on (a container bridge on an
	// overlapping subnet, say): not answered.
	if rp, ok := r.decide(legacy, ap("198.51.100.7:40000"), 99, now); ok {
		t.Errorf("query on interface 99: answered %+v", rp)
	}
	// Where the system does not say, the subnet decides and the routes send it.
	if rp, ok := r.decide(legacy, ap("198.51.100.8:40000"), 0, now); !ok || rp.out != 0 {
		t.Errorf("interface unknown: %+v %v; want an answer by subnet, out 0", rp, ok)
	}

	// The asker is checked against the arrival interface's subnet only: a
	// /25 listed first, and a /24 over it. 192.0.2.127 is the /25's
	// broadcast address but a host on the /24.
	half := lan.Iface{Name: "eth9", Index: 9, Addr: netip.MustParseAddr("192.0.2.1"), Prefix: netip.MustParsePrefix("192.0.2.0/25")}
	r.ifaces = []lan.Iface{half, wlan}
	if _, ok := r.decide(legacy, ap("192.0.2.127:40000"), wlan.Index, now); !ok {
		t.Error("a host on wlan0's /24 that is the /25's broadcast address: not answered")
	}
	if rp, ok := r.decide(legacy, ap("192.0.2.127:40001"), half.Index, now); ok {
		t.Errorf("the /25's broadcast address on the /25: answered %+v", rp)
	}
}

// #192 on real sockets: the read reports the interface a packet came in on,
// and a direct reply goes out of the interface it names, not wherever the
// routes would send it (an interface that does not exist fails the send).
func TestReadsAndRepliesOnTheArrivalInterface(t *testing.T) {
	if !pinReplies {
		t.Skip("this system does not pin replies to an interface")
	}
	s := openDB(t)
	s.listenAddr = "127.0.0.1:0"
	s.allowLoopback = true
	lo := loopback(t)
	r, err := s.listen([]lan.Iface{lo})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = r.conn.Close() })
	if r.pc == nil {
		t.Fatal("the responder cannot read which interface a packet came in on")
	}
	c := listener(t)
	if _, err := c.WriteToUDPAddrPort([]byte("hi"), r.conn.LocalAddr().(*net.UDPAddr).AddrPort()); err != nil {
		t.Fatal(err)
	}
	_ = r.conn.SetReadDeadline(time.Now().Add(2 * time.Second))
	buf := make([]byte, maxPacket)
	n, src, ifIndex, err := r.read(buf)
	if err != nil || string(buf[:n]) != "hi" || ifIndex != lo.Index || src != c.LocalAddr().(*net.UDPAddr).AddrPort() {
		t.Fatalf("read: %q from %v on interface %d, %v; want hi from %v on %d", buf[:n], src, ifIndex, err, c.LocalAddr(), lo.Index)
	}
	to := c.LocalAddr().(*net.UDPAddr).AddrPort()
	if err := r.send(reply{b: []byte("back"), to: to, out: lo.Index}); err != nil {
		t.Fatalf("send out of loopback: %v", err)
	}
	_ = c.SetReadDeadline(time.Now().Add(2 * time.Second))
	if n, err := c.Read(buf); err != nil || string(buf[:n]) != "back" {
		t.Fatalf("reply out of loopback: %q %v", buf[:n], err)
	}
	if err := r.send(reply{b: []byte("lost"), to: to, out: 1 << 20}); err == nil {
		t.Fatal("a reply out of an interface that does not exist was sent: the interface is not used")
	}
}

// A clash is logged once an hour in all: forged answers from changing
// addresses must not write a line each.
func TestClashLogIsLimitedWhoeverSends(t *testing.T) {
	t.Parallel()
	r := testResponder(t)
	var buf bytes.Buffer
	r.svc.opt.Log = slog.New(slog.NewTextHandler(&buf, nil))
	now := time.Now()
	lines := func() int { return strings.Count(buf.String(), "another host advertises") }
	for i := range 20 {
		r.svc.noteClash(netip.AddrFrom4([4]byte{192, 0, 2, byte(60 + i%2)}), now.Add(time.Duration(i)*time.Second))
	}
	if n := lines(); n != 1 {
		t.Errorf("20 clashes from two addresses in 20 s logged %d lines, want 1", n)
	}
	r.svc.noteClash(netip.MustParseAddr("192.0.2.60"), now.Add(time.Hour))
	if n := lines(); n != 2 {
		t.Errorf("an hour later: %d lines, want 2", n)
	}
}
