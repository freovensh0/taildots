package tailnet

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"sort"
	"strings"
	"sync"

	"github.com/sagernet/tailscale/client/local"
	"github.com/sagernet/tailscale/ipn"
	"github.com/sagernet/tailscale/ipn/ipnstate"
	"github.com/sagernet/tailscale/tailcfg"
	"github.com/sagernet/tailscale/tsnet"
)

type TSNetConfig struct {
	Dir      string
	Hostname string
	AuthKey  string
	Port     int
}

type TSNetNode struct {
	cfg      TSNetConfig
	mu       sync.Mutex
	server   *tsnet.Server
	client   *local.Client
	loopback *LoopbackEndpoint

	statusFunc    func(context.Context) (*ipnstate.Status, error)
	prefsFunc     func(context.Context) (*ipn.Prefs, error)
	editPrefsFunc func(context.Context, *ipn.MaskedPrefs) (*ipn.Prefs, error)
	loopbackFunc  func() (string, string, error)
	dnsConfigFunc func(context.Context) (TailnetDNSConfig, error)
}

func newTSNetServer(cfg TSNetConfig) *tsnet.Server {
	return &tsnet.Server{
		Dir:      cfg.Dir,
		Hostname: cfg.Hostname,
		AuthKey:  cfg.AuthKey,
		Logf:     func(string, ...any) {},
		UserLogf: func(string, ...any) {},
	}
}

func NewTSNetNode(cfg TSNetConfig) *TSNetNode {
	if cfg.Port == 0 {
		cfg.Port = 47821
	}
	return &TSNetNode{cfg: cfg, server: newTSNetServer(cfg)}
}

func (n *TSNetNode) restart(cfg TSNetConfig) error {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.server != nil {
		_ = n.server.Close()
		n.server = nil
		n.client = nil
	}
	n.loopback = nil
	n.cfg = cfg
	n.server = newTSNetServer(cfg)
	return nil
}

func (n *TSNetNode) Start(ctx context.Context) error {
	n.mu.Lock()
	srv := n.server
	n.mu.Unlock()
	if srv == nil {
		return errors.New("tsnet node not initialized")
	}
	if err := srv.Start(); err != nil {
		return err
	}
	lc, err := srv.LocalClient()
	if err != nil {
		return err
	}
	n.mu.Lock()
	n.client = lc
	n.mu.Unlock()
	return nil
}

func (n *TSNetNode) UpdateHostname(hostname string) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.server != nil {
		n.server.Hostname = hostname
	}
	n.cfg.Hostname = hostname
}

func (n *TSNetNode) Authenticate(ctx context.Context, authKey, hostname string) error {
	cfg := n.cfg
	cfg.AuthKey = authKey
	cfg.Hostname = hostname
	if err := n.restart(cfg); err != nil {
		return err
	}
	return n.Start(ctx)
}

func (n *TSNetNode) hasClient() bool {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.statusFunc != nil || (n.client != nil && n.server != nil)
}

func (n *TSNetNode) fetchStatus(ctx context.Context) (*ipnstate.Status, error) {
	n.mu.Lock()
	fn := n.statusFunc
	lc := n.client
	n.mu.Unlock()
	if fn != nil {
		return fn(ctx)
	}
	if lc == nil {
		return nil, ErrOffline
	}
	return lc.Status(ctx)
}

func (n *TSNetNode) fetchPrefs(ctx context.Context) (*ipn.Prefs, error) {
	n.mu.Lock()
	fn := n.prefsFunc
	lc := n.client
	n.mu.Unlock()
	if fn != nil {
		return fn(ctx)
	}
	if lc == nil {
		return nil, ErrSignedOut
	}
	return lc.GetPrefs(ctx)
}

func (n *TSNetNode) editPrefs(ctx context.Context, mp *ipn.MaskedPrefs) (*ipn.Prefs, error) {
	n.mu.Lock()
	fn := n.editPrefsFunc
	lc := n.client
	n.mu.Unlock()
	if fn != nil {
		return fn(ctx, mp)
	}
	if lc == nil {
		return nil, ErrSignedOut
	}
	return lc.EditPrefs(ctx, mp)
}

func (n *TSNetNode) Status(ctx context.Context) (Status, error) {
	ready := n.hasClient()
	n.mu.Lock()
	hostname := n.cfg.Hostname
	n.mu.Unlock()
	if !ready {
		return Status{State: StateStarting, DeviceName: hostname}, nil
	}
	st, err := n.fetchStatus(ctx)
	if err != nil {
		return Status{State: StateOffline, DeviceName: hostname, Error: err.Error()}, nil
	}
	return statusFromIPN(st, hostname), nil
}

func statusFromIPN(st *ipnstate.Status, hostname string) Status {
	out := Status{DeviceName: hostname, AuthURL: st.AuthURL}
	if st.Self != nil {
		out.DeviceName = st.Self.HostName
		if out.DeviceName == "" {
			out.DeviceName = hostname
		}
		out.DeviceID = string(st.Self.ID)
	}
	out.IPs = append(out.IPs, st.TailscaleIPs...)
	switch st.BackendState {
	case "Running":
		out.State = StateRunning
	case "NeedsLogin":
		out.State = StateNeedsLogin
	case "Starting":
		out.State = StateStarting
	case "Stopped", "NoState":
		out.State = StateStopped
	default:
		if len(st.Health) > 0 {
			out.State = StateOffline
			out.Error = strings.Join(st.Health, "; ")
		} else {
			out.State = StateConnecting
		}
	}
	if out.AuthURL != "" && out.State != StateRunning {
		out.State = StateNeedsLogin
	}
	out.MagicDNSSuffix = magicDNSSuffix(st)
	out.TailnetRanges = tailnetRanges(st)
	return out
}

func magicDNSSuffix(st *ipnstate.Status) string {
	suffix := ""
	if st.CurrentTailnet != nil && st.CurrentTailnet.MagicDNSSuffix != "" {
		suffix = st.CurrentTailnet.MagicDNSSuffix
	} else {
		suffix = st.MagicDNSSuffix
	}
	return strings.Trim(suffix, ".")
}

func tailnetRanges(st *ipnstate.Status) []string {
	const cgnatText = "100.64.0.0/10"
	cgnat := netip.MustParsePrefix(cgnatText)
	seen := map[string]bool{cgnatText: true}
	ranges := []string{cgnatText}
	add := func(p netip.Prefix) {
		p = p.Masked()
		if !p.IsValid() || !p.Addr().Is4() || p.Bits() <= 0 {
			return
		}
		if cgnat.Overlaps(p) {
			return
		}
		text := p.String()
		if seen[text] {
			return
		}
		seen[text] = true
		ranges = append(ranges, text)
	}
	for _, peer := range st.Peer {
		if peer == nil {
			continue
		}
		if peer.AllowedIPs != nil {
			for _, p := range peer.AllowedIPs.AsSlice() {
				add(p)
			}
		}
		if peer.PrimaryRoutes != nil {
			for _, p := range peer.PrimaryRoutes.AsSlice() {
				add(p)
			}
		}
	}
	if len(ranges) > 1 {
		sort.Strings(ranges[1:])
	}
	return ranges
}

func peersFromIPN(st *ipnstate.Status) []Peer {
	peers := make([]Peer, 0, len(st.Peer))
	for _, p := range st.Peer {
		if p == nil || p.ID == "" {
			continue
		}
		peer := Peer{
			NodeID:         string(p.ID),
			Name:           peerName(p),
			Online:         p.Online,
			ExitNodeOption: p.ExitNodeOption,
			ExitNode:       p.ExitNode,
		}
		peer.IPs = make([]netip.Addr, 0, len(p.TailscaleIPs))
		peer.IPs = append(peer.IPs, p.TailscaleIPs...)
		peers = append(peers, peer)
	}
	return peers
}

func currentExitNodeID(st *ipnstate.Status, prefs *ipn.Prefs) string {
	if prefs != nil && prefs.ExitNodeID != "" {
		return string(prefs.ExitNodeID)
	}
	if st.ExitNodeStatus != nil && st.ExitNodeStatus.ID != "" {
		return string(st.ExitNodeStatus.ID)
	}
	for _, p := range st.Peer {
		if p != nil && p.ExitNode && p.ID != "" {
			return string(p.ID)
		}
	}
	return ""
}

func (n *TSNetNode) TailnetStatus(ctx context.Context) (TailnetStatus, error) {
	n.mu.Lock()
	hostname := n.cfg.Hostname
	n.mu.Unlock()
	if !n.hasClient() {
		return TailnetStatus{
			State:      StateStarting,
			DeviceName: hostname,
			Ranges:     []string{"100.64.0.0/10"},
			Peers:      []Peer{},
		}, nil
	}
	st, err := n.fetchStatus(ctx)
	if err != nil {
		return TailnetStatus{
			State:      StateOffline,
			DeviceName: hostname,
			Ranges:     []string{"100.64.0.0/10"},
			Peers:      []Peer{},
			Error:      "Tailscale status is unavailable.",
		}, nil
	}
	status := statusFromIPN(st, hostname)
	out := TailnetStatus{
		State:          status.State,
		SignedIn:       status.State == StateRunning,
		DeviceName:     status.DeviceName,
		MagicDNSSuffix: status.MagicDNSSuffix,
		Ranges:         status.TailnetRanges,
		Peers:          []Peer{},
		Error:          status.Error,
	}
	if out.SignedIn {
		out.Peers = peersFromIPN(st)
		var prefs *ipn.Prefs
		if p, err := n.fetchPrefs(ctx); err == nil {
			prefs = p
		}
		out.CurrentExitNodeID = currentExitNodeID(st, prefs)
		if prefs != nil {
			out.ControlURL = prefs.ControlURL
			if out.ControlURL == "" {
				out.ControlURL = ipn.DefaultControlURL
			} else if ipn.IsLoginServerSynonym(out.ControlURL) {
				out.ControlURL = ipn.DefaultControlURL
			}
		}
	}
	return out, nil
}

func (n *TSNetNode) Loopback(ctx context.Context) (LoopbackEndpoint, error) {
	_ = ctx
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.loopback != nil {
		return *n.loopback, nil
	}
	var (
		addr string
		cred string
		err  error
	)
	if n.loopbackFunc != nil {
		addr, cred, err = n.loopbackFunc()
	} else {
		if n.server == nil {
			return LoopbackEndpoint{}, ErrLoopbackUnavailable
		}
		addr, cred, _, err = n.server.Loopback()
	}
	if err != nil || addr == "" || cred == "" {
		return LoopbackEndpoint{}, ErrLoopbackUnavailable
	}
	endpoint := LoopbackEndpoint{Address: addr, Username: "tsnet", Password: cred}
	n.loopback = &endpoint
	return endpoint, nil
}

func (n *TSNetNode) SetExitNode(ctx context.Context, nodeID string) error {
	nodeID = strings.TrimSpace(nodeID)
	if nodeID == "" {
		return ErrExitNodeMissing
	}
	st, err := n.TailnetStatus(ctx)
	if err != nil || !st.SignedIn {
		return ErrSignedOut
	}
	var peer *Peer
	for i := range st.Peers {
		if st.Peers[i].NodeID == nodeID {
			peer = &st.Peers[i]
			break
		}
	}
	if peer == nil {
		return ErrExitNodeMissing
	}
	if !peer.Online {
		return ErrExitNodeOffline
	}
	if !peer.ExitNodeOption {
		return ErrExitNodeNotExit
	}
	mp := &ipn.MaskedPrefs{
		Prefs: ipn.Prefs{
			ExitNodeID:             tailcfg.StableNodeID(nodeID),
			ExitNodeIP:             netip.Addr{},
			ExitNodeAllowLANAccess: false,
		},
		ExitNodeIDSet:             true,
		ExitNodeIPSet:             true,
		ExitNodeAllowLANAccessSet: true,
	}
	if _, err := n.editPrefs(ctx, mp); err != nil {
		return errors.New("The Tailscale exit node preference couldn't be updated. Try again.")
	}
	return nil
}

func (n *TSNetNode) ClearExitNode(ctx context.Context) error {
	st, err := n.TailnetStatus(ctx)
	if err != nil || !st.SignedIn {
		return ErrSignedOut
	}
	mp := &ipn.MaskedPrefs{
		Prefs: ipn.Prefs{
			ExitNodeIP:             netip.Addr{},
			ExitNodeAllowLANAccess: false,
		},
		ExitNodeIDSet:             true,
		ExitNodeIPSet:             true,
		ExitNodeAllowLANAccessSet: true,
	}
	if _, err := n.editPrefs(ctx, mp); err != nil {
		return errors.New("The Tailscale exit node preference couldn't be cleared. Try again.")
	}
	return nil
}

func (n *TSNetNode) WhoIs(ctx context.Context, remoteAddr string) (string, string, error) {
	n.mu.Lock()
	lc := n.client
	n.mu.Unlock()
	if lc == nil {
		return "", "", ErrOffline
	}
	host, _, err := net.SplitHostPort(remoteAddr)
	if err != nil {
		host = remoteAddr
	}
	resp, err := lc.WhoIs(ctx, host)
	if err != nil {
		return "", "", err
	}
	if resp == nil || resp.Node == nil {
		return "", "", errors.New("unknown tailnet peer")
	}
	name := resp.Node.ComputedName
	if name == "" {
		name = resp.Node.Name
	}
	return string(resp.Node.StableID), name, nil
}

func (n *TSNetNode) Peers(ctx context.Context) ([]Peer, error) {
	if !n.hasClient() {
		return nil, nil
	}
	st, err := n.fetchStatus(ctx)
	if err != nil {
		return nil, err
	}
	return peersFromIPN(st), nil
}

func peerName(p *ipnstate.PeerStatus) string {
	if p.HostName != "" {
		return p.HostName
	}
	return strings.TrimSuffix(p.DNSName, ".")
}

func (n *TSNetNode) Listen(port int) (net.Listener, error) {
	n.mu.Lock()
	srv := n.server
	n.mu.Unlock()
	if srv == nil {
		return nil, errors.New("tsnet node not initialized")
	}
	return srv.Listen("tcp", fmt.Sprintf(":%d", port))
}

func (n *TSNetNode) Dial(ctx context.Context, nodeID string) (net.Conn, error) {
	peers, err := n.Peers(ctx)
	if err != nil {
		return nil, err
	}
	for _, p := range peers {
		if p.NodeID != nodeID && (len(p.IPs) == 0 || p.IPs[0].String() != nodeID) {
			continue
		}
		if len(p.IPs) == 0 {
			return nil, ErrOffline
		}
		return n.dialViaServer(ctx, net.JoinHostPort(p.IPs[0].String(), "47821"))
	}
	if ip, err := netip.ParseAddr(nodeID); err == nil {
		return n.dialViaServer(ctx, net.JoinHostPort(ip.String(), "47821"))
	}
	return nil, ErrOffline
}

func (n *TSNetNode) dialViaServer(ctx context.Context, host string) (net.Conn, error) {
	n.mu.Lock()
	srv := n.server
	n.mu.Unlock()
	if srv == nil {
		return nil, ErrOffline
	}
	type result struct {
		conn net.Conn
		err  error
	}
	ch := make(chan result, 1)
	go func() {
		conn, err := srv.Dial(ctx, "tcp", host)
		ch <- result{conn, err}
	}()
	select {
	case <-ctx.Done():
		return nil, ctx.Err()
	case r := <-ch:
		return r.conn, r.err
	}
}

func (n *TSNetNode) DialAddr(ctx context.Context, addr string) (net.Conn, error) {
	n.mu.Lock()
	srv := n.server
	n.mu.Unlock()
	if srv == nil {
		return nil, ErrOffline
	}
	return srv.Dial(ctx, "tcp", addr)
}

func (n *TSNetNode) Close() error {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.server != nil {
		err := n.server.Close()
		n.server = nil
		n.client = nil
		n.loopback = nil
		return err
	}
	return nil
}

type MockNode struct {
	mu          sync.Mutex
	StatusVal   Status
	PeerList    []Peer
	WhoIsMap    map[string][2]string
	Listeners   map[int]net.Listener
	ListenCalls int
	DialFunc    func(ctx context.Context, addr string) (net.Conn, error)

	LoopbackVal           LoopbackEndpoint
	LoopbackErr           error
	LoopbackCalls         int
	TailnetStatusVal      TailnetStatus
	TailnetStatusErr      error
	TailnetDNSConfigVal   TailnetDNSConfig
	TailnetDNSConfigErr   error
	TailnetDNSConfigCalls int
	SetExitErr            error
	ClearExitErr          error
	SetExitCalls          []string
	ClearExitCalls        int
}

func (m *MockNode) Start(ctx context.Context) error { return nil }

func (m *MockNode) Status(ctx context.Context) (Status, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.StatusVal, nil
}

func (m *MockNode) WhoIs(ctx context.Context, remoteAddr string) (string, string, error) {
	if m.WhoIsMap == nil {
		return "", "", errors.New("no whois")
	}
	host, _, err := net.SplitHostPort(remoteAddr)
	if err == nil {
		remoteAddr = host
	}
	v, ok := m.WhoIsMap[remoteAddr]
	if !ok {
		return "", "", errors.New("peer not found")
	}
	return v[0], v[1], nil
}

func (m *MockNode) Peers(ctx context.Context) ([]Peer, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	return append([]Peer(nil), m.PeerList...), nil
}

func (m *MockNode) Listen(port int) (net.Listener, error) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return nil, err
	}
	m.mu.Lock()
	if m.Listeners == nil {
		m.Listeners = map[int]net.Listener{}
	}
	m.Listeners[port] = ln
	m.ListenCalls++
	m.mu.Unlock()
	return ln, nil
}

func (m *MockNode) Dial(ctx context.Context, nodeID string) (net.Conn, error) {
	if m.DialFunc != nil {
		return m.DialFunc(ctx, nodeID)
	}
	return nil, ErrOffline
}

func (m *MockNode) DialAddr(ctx context.Context, addr string) (net.Conn, error) {
	if m.DialFunc != nil {
		return m.DialFunc(ctx, addr)
	}
	return nil, ErrOffline
}

func (m *MockNode) ListenerAddr(port int) string {
	m.mu.Lock()
	defer m.mu.Unlock()
	ln := m.Listeners[port]
	if ln == nil {
		return ""
	}
	return ln.Addr().String()
}

func (m *MockNode) ListenCount() int {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.ListenCalls
}

func (m *MockNode) Loopback(ctx context.Context) (LoopbackEndpoint, error) {
	_ = ctx
	m.mu.Lock()
	defer m.mu.Unlock()
	m.LoopbackCalls++
	if m.LoopbackErr != nil {
		return LoopbackEndpoint{}, m.LoopbackErr
	}
	return m.LoopbackVal, nil
}

func (m *MockNode) TailnetStatus(ctx context.Context) (TailnetStatus, error) {
	_ = ctx
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.TailnetStatusErr != nil {
		return TailnetStatus{}, m.TailnetStatusErr
	}
	out := m.TailnetStatusVal
	out.Peers = append([]Peer(nil), out.Peers...)
	out.Ranges = append([]string(nil), out.Ranges...)
	return out, nil
}

func (m *MockNode) TailnetDNSConfig(ctx context.Context) (TailnetDNSConfig, error) {
	_ = ctx
	m.mu.Lock()
	defer m.mu.Unlock()
	m.TailnetDNSConfigCalls++
	if m.TailnetDNSConfigErr != nil {
		return TailnetDNSConfig{}, m.TailnetDNSConfigErr
	}
	return m.TailnetDNSConfigVal, nil
}

func (m *MockNode) SetExitNode(ctx context.Context, nodeID string) error {
	_ = ctx
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.SetExitErr != nil {
		return m.SetExitErr
	}
	m.SetExitCalls = append(m.SetExitCalls, nodeID)
	for i := range m.PeerList {
		m.PeerList[i].ExitNode = m.PeerList[i].NodeID == nodeID
	}
	return nil
}

func (m *MockNode) ClearExitNode(ctx context.Context) error {
	_ = ctx
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.ClearExitErr != nil {
		return m.ClearExitErr
	}
	m.ClearExitCalls++
	for i := range m.PeerList {
		m.PeerList[i].ExitNode = false
	}
	return nil
}

func (m *MockNode) Close() error {
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, ln := range m.Listeners {
		_ = ln.Close()
	}
	return nil
}
