package tailnet

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"strings"
	"testing"

	"github.com/sagernet/tailscale/ipn"
	"github.com/sagernet/tailscale/ipn/ipnstate"
	"github.com/sagernet/tailscale/tailcfg"
	"github.com/sagernet/tailscale/types/key"
	"github.com/sagernet/tailscale/types/views"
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

func TestTSNetNodeLoopbackCachesAndResetsOnRestart(t *testing.T) {
	dir := t.TempDir()
	n := NewTSNetNode(TSNetConfig{Dir: dir, Hostname: "phone", Port: 47821})
	calls := 0
	n.loopbackFunc = func() (string, string, error) {
		calls++
		return "127.0.0.1:41000", "ephemeral-proxy-secret", nil
	}
	ctx := context.Background()
	first, err := n.Loopback(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if calls != 1 || first.Address != "127.0.0.1:41000" || first.Username != "tsnet" || first.Password != "ephemeral-proxy-secret" {
		t.Fatalf("loopback = %+v calls=%d", first, calls)
	}
	second, err := n.Loopback(ctx)
	if err != nil || second != first || calls != 1 {
		t.Fatalf("cached loopback = %+v calls=%d err=%v", second, calls, err)
	}
	n.mu.Lock()
	n.server = nil
	n.mu.Unlock()
	if err := n.restart(TSNetConfig{Dir: dir, Hostname: "phone", Port: 47821}); err != nil {
		t.Fatal(err)
	}
	if _, err := n.Loopback(ctx); err != nil {
		t.Fatal(err)
	}
	if calls != 2 {
		t.Fatalf("loopback calls after restart = %d, want 2", calls)
	}
	n.loopbackFunc = func() (string, string, error) { return "", "", errors.New("secret detail") }
	n.mu.Lock()
	n.server = nil
	n.mu.Unlock()
	if err := n.restart(TSNetConfig{Dir: dir, Hostname: "phone", Port: 47821}); err != nil {
		t.Fatal(err)
	}
	if _, err := n.Loopback(ctx); !errors.Is(err, ErrLoopbackUnavailable) {
		t.Fatalf("failed loopback error = %v", err)
	}
	if strings.Contains(ErrLoopbackUnavailable.Error(), "secret") {
		t.Fatal("loopback error leaked detail")
	}
}

func TestTSNetNodeExitPrefsSetClearAndValidation(t *testing.T) {
	ctx := context.Background()
	exitIPs := views.SliceOf([]netip.Addr{netip.MustParseAddr("100.64.0.9")})
	running := func(context.Context) (*ipnstate.Status, error) {
		return &ipnstate.Status{
			BackendState:   "Running",
			TailscaleIPs:   []netip.Addr{netip.MustParseAddr("100.64.0.1")},
			MagicDNSSuffix: "example.ts.net.",
			Peer: map[key.NodePublic]*ipnstate.PeerStatus{
				key.NewNode().Public(): {
					ID:             "exit-online",
					HostName:       "exit-online",
					TailscaleIPs:   []netip.Addr{netip.MustParseAddr("100.64.0.9")},
					Online:         true,
					ExitNodeOption: true,
				},
				key.NewNode().Public(): {
					ID:             "exit-offline",
					HostName:       "exit-offline",
					TailscaleIPs:   exitIPs.AsSlice(),
					Online:         false,
					ExitNodeOption: true,
				},
				key.NewNode().Public(): {
					ID:             "plain-online",
					HostName:       "plain-online",
					Online:         true,
					ExitNodeOption: false,
				},
			},
		}, nil
	}
	n := NewTSNetNode(TSNetConfig{Dir: t.TempDir(), Hostname: "phone", Port: 47821})
	n.statusFunc = running
	n.prefsFunc = func(context.Context) (*ipn.Prefs, error) {
		return &ipn.Prefs{ExitNodeID: tailcfg.StableNodeID("exit-online")}, nil
	}
	var edits []*ipn.MaskedPrefs
	n.editPrefsFunc = func(ctx context.Context, mp *ipn.MaskedPrefs) (*ipn.Prefs, error) {
		edits = append(edits, mp)
		return &ipn.Prefs{}, nil
	}
	if err := n.SetExitNode(ctx, "exit-online"); err != nil {
		t.Fatal(err)
	}
	if len(edits) != 1 {
		t.Fatalf("edit calls = %d", len(edits))
	}
	set := edits[0]
	if !set.ExitNodeIDSet || set.ExitNodeID != tailcfg.StableNodeID("exit-online") || !set.ExitNodeIPSet || set.ExitNodeIP.IsValid() || !set.ExitNodeAllowLANAccessSet || set.ExitNodeAllowLANAccess {
		t.Fatalf("set masked prefs = %+v", set)
	}
	if err := n.ClearExitNode(ctx); err != nil {
		t.Fatal(err)
	}
	clear := edits[1]
	if !clear.ExitNodeIDSet || clear.ExitNodeID != "" || !clear.ExitNodeIPSet || clear.ExitNodeIP.IsValid() || !clear.ExitNodeAllowLANAccessSet || clear.ExitNodeAllowLANAccess {
		t.Fatalf("clear masked prefs = %+v", clear)
	}
	if err := n.SetExitNode(ctx, "missing"); !errors.Is(err, ErrExitNodeMissing) {
		t.Fatalf("missing exit error = %v", err)
	}
	if err := n.SetExitNode(ctx, "exit-offline"); !errors.Is(err, ErrExitNodeOffline) {
		t.Fatalf("offline exit error = %v", err)
	}
	if err := n.SetExitNode(ctx, "plain-online"); !errors.Is(err, ErrExitNodeNotExit) {
		t.Fatalf("non-exit error = %v", err)
	}
	n.editPrefsFunc = func(context.Context, *ipn.MaskedPrefs) (*ipn.Prefs, error) {
		return nil, errors.New("localapi secret ephem-cred-123")
	}
	if err := n.SetExitNode(ctx, "exit-online"); err == nil || strings.Contains(err.Error(), "ephem-cred-123") {
		t.Fatalf("edit failure error = %v", err)
	}
	n.statusFunc = func(context.Context) (*ipnstate.Status, error) {
		return &ipnstate.Status{BackendState: "NeedsLogin"}, nil
	}
	if err := n.SetExitNode(ctx, "exit-online"); !errors.Is(err, ErrSignedOut) {
		t.Fatalf("signed out set error = %v", err)
	}
	if err := n.ClearExitNode(ctx); !errors.Is(err, ErrSignedOut) {
		t.Fatalf("signed out clear error = %v", err)
	}
}

func TestTSNetNodeTailnetStatusCatalogRangesAndCurrentExit(t *testing.T) {
	ctx := context.Background()
	prefs := views.SliceOf([]netip.Prefix{
		netip.MustParsePrefix("100.64.0.5/32"),
		netip.MustParsePrefix("192.168.1.0/24"),
		netip.MustParsePrefix("0.0.0.0/0"),
		netip.MustParsePrefix("2001:db8::/32"),
	})
	primary := views.SliceOf([]netip.Prefix{netip.MustParsePrefix("10.20.0.0/16")})
	n := NewTSNetNode(TSNetConfig{Dir: t.TempDir(), Hostname: "phone", Port: 47821})
	n.statusFunc = func(context.Context) (*ipnstate.Status, error) {
		return &ipnstate.Status{
			BackendState:   "Running",
			TailscaleIPs:   []netip.Addr{netip.MustParseAddr("100.64.0.1")},
			MagicDNSSuffix: "legacy.example.ts.net.",
			CurrentTailnet: &ipnstate.TailnetStatus{MagicDNSSuffix: "example.ts.net."},
			Peer: map[key.NodePublic]*ipnstate.PeerStatus{
				key.NewNode().Public(): {
					ID:             "exit-online",
					HostName:       "Exit One",
					TailscaleIPs:   []netip.Addr{netip.MustParseAddr("100.64.0.9")},
					AllowedIPs:     &prefs,
					PrimaryRoutes:  &primary,
					Online:         true,
					ExitNodeOption: true,
					ExitNode:       true,
				},
				key.NewNode().Public(): {
					ID:           "laptop",
					HostName:     "laptop",
					TailscaleIPs: []netip.Addr{netip.MustParseAddr("100.64.0.7")},
					Online:       true,
				},
			},
		}, nil
	}
	n.prefsFunc = func(context.Context) (*ipn.Prefs, error) {
		return &ipn.Prefs{ExitNodeID: tailcfg.StableNodeID("exit-online")}, nil
	}
	st, err := n.TailnetStatus(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if !st.SignedIn || st.State != StateRunning || st.MagicDNSSuffix != "example.ts.net" {
		t.Fatalf("tailnet status = %+v", st)
	}
	if st.CurrentExitNodeID != "exit-online" {
		t.Fatalf("current exit = %q", st.CurrentExitNodeID)
	}
	wantRanges := []string{"100.64.0.0/10", "10.20.0.0/16", "192.168.1.0/24"}
	if strings.Join(st.Ranges, ",") != strings.Join(wantRanges, ",") {
		t.Fatalf("ranges = %v, want %v", st.Ranges, wantRanges)
	}
	if len(st.Peers) != 2 {
		t.Fatalf("peers = %+v", st.Peers)
	}
	var exit, laptop Peer
	for _, p := range st.Peers {
		if p.NodeID == "exit-online" {
			exit = p
		}
		if p.NodeID == "laptop" {
			laptop = p
		}
	}
	if !exit.ExitNodeOption || !exit.ExitNode || !exit.Online || len(exit.IPs) != 1 || exit.IPs[0].String() != "100.64.0.9" {
		t.Fatalf("exit peer = %+v", exit)
	}
	if laptop.ExitNodeOption || laptop.ExitNode || !laptop.Online {
		t.Fatalf("laptop peer = %+v", laptop)
	}

	n.statusFunc = func(context.Context) (*ipnstate.Status, error) {
		return &ipnstate.Status{BackendState: "NeedsLogin"}, nil
	}
	signedOut, err := n.TailnetStatus(ctx)
	if err != nil || signedOut.SignedIn || signedOut.State != StateNeedsLogin || len(signedOut.Peers) != 0 {
		t.Fatalf("signed out status = %+v err=%v", signedOut, err)
	}
	n.statusFunc = func(context.Context) (*ipnstate.Status, error) {
		return nil, errors.New("api secret cred-999")
	}
	offline, err := n.TailnetStatus(ctx)
	if err != nil || offline.SignedIn || offline.State != StateOffline || offline.Error == "" || strings.Contains(offline.Error, "cred-999") {
		t.Fatalf("offline status = %+v err=%v", offline, err)
	}
}
