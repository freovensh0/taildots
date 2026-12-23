package tailnet

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"testing"
)

func TestResolverSetGetAndFirstIP(t *testing.T) {
	r := NewResolver()
	ip1 := netip.MustParseAddr("100.64.0.1")
	ip2 := netip.MustParseAddr("100.64.0.2")
	r.Set([]Peer{{NodeID: "a", Name: "alpha", IPs: []netip.Addr{ip1, ip2}, Online: true}, {NodeID: "b", Name: "beta", Online: true}})
	p, ok := r.Get("a")
	if !ok || !p.Online || len(p.IPs) != 2 {
		t.Fatalf("peer a = %+v ok=%v", p, ok)
	}
	if got, ok := r.FirstIP("a"); !ok || got != ip1 {
		t.Fatalf("first ip = %v ok=%v", got, ok)
	}
	if _, ok := r.FirstIP("b"); ok {
		t.Fatal("expected no ip for b")
	}
	if _, ok := r.FirstIP("missing"); ok {
		t.Fatal("expected missing peer to have no ip")
	}
	r.Set([]Peer{{NodeID: "b", Name: "beta", Online: true}})
	p, ok = r.Get("a")
	if !ok || p.Online || p.Name != "alpha" {
		t.Fatalf("removed peer should be retained offline: %+v", p)
	}
}

func TestMockNode(t *testing.T) {
	ctx := context.Background()
	m := &MockNode{
		StatusVal: Status{State: StateRunning, DeviceName: "mock", DeviceID: "id-1"},
		PeerList:  []Peer{{NodeID: "p1", Name: "peer", Online: true}},
		WhoIsMap:  map[string][2]string{"100.64.1.2": {"node-p1", "peer"}},
	}
	if err := m.Start(ctx); err != nil {
		t.Fatal(err)
	}
	st, err := m.Status(ctx)
	if err != nil || st.State != StateRunning || st.DeviceID != "id-1" {
		t.Fatalf("status = %+v err=%v", st, err)
	}
	id, name, err := m.WhoIs(ctx, "100.64.1.2:5000")
	if err != nil || id != "node-p1" || name != "peer" {
		t.Fatalf("whois = %q %q %v", id, name, err)
	}
	if _, _, err := m.WhoIs(ctx, "100.64.9.9:1"); err == nil {
		t.Fatal("expected unknown peer error")
	}
	peers, err := m.Peers(ctx)
	if err != nil || len(peers) != 1 || peers[0].NodeID != "p1" {
		t.Fatalf("peers = %+v err=%v", peers, err)
	}
	ln, err := m.Listen(47821)
	if err != nil {
		t.Fatal(err)
	}
	if m.Listeners[47821] == nil {
		t.Fatal("listener not recorded")
	}
	if _, err := m.Dial(ctx, "p1"); !errors.Is(err, ErrOffline) {
		t.Fatalf("dial without func = %v", err)
	}
	_ = m.Close()
	if _, err := m.Listen(1234); err != nil {
		t.Fatalf("unexpected listen error after close: %v", err)
	}
	_ = ln.Close()
}

func TestMockNodeDialFuncAndEmptyWhoIs(t *testing.T) {
	ctx := context.Background()
	m := &MockNode{}
	if _, _, err := m.WhoIs(ctx, "1.2.3.4:1"); err == nil {
		t.Fatal("expected no whois error")
	}
	called := ""
	m.DialFunc = func(ctx context.Context, addr string) (net.Conn, error) {
		called = addr
		return nil, errors.New("boom")
	}
	if _, err := m.DialAddr(ctx, "100.64.0.9:1"); err == nil || called != "100.64.0.9:1" {
		t.Fatalf("DialAddr = %v called=%q", err, called)
	}
	if _, err := m.Dial(ctx, "target"); err == nil || called != "target" {
		t.Fatalf("Dial = %v called=%q", err, called)
	}
}

func TestNewTSNetNodeInitializesServer(t *testing.T) {
	dir := t.TempDir()
	n := NewTSNetNode(TSNetConfig{Dir: dir, Hostname: "phone", Port: 47821})
	n.mu.Lock()
	srv := n.server
	n.mu.Unlock()
	if srv == nil {
		t.Fatal("tsnet server was not initialized")
	}
	if srv.Dir != dir || srv.Hostname != "phone" || srv.AuthKey != "" {
		t.Fatalf("server config = %+v", srv)
	}
	n.UpdateHostname("tablet")
	if n.server.Hostname != "tablet" {
		t.Fatalf("hostname = %q", n.server.Hostname)
	}
}
