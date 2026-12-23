package tailnet

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"strings"
	"sync"

	"tailscale.com/client/local"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/tsnet"
)

type TSNetConfig struct {
	Dir      string
	Hostname string
	AuthKey  string
	Port     int
}

type TSNetNode struct {
	cfg    TSNetConfig
	mu     sync.Mutex
	server *tsnet.Server
	client *local.Client
}

func newTSNetServer(cfg TSNetConfig) *tsnet.Server {
	return &tsnet.Server{
		Dir:      cfg.Dir,
		Hostname: cfg.Hostname,
		AuthKey:  cfg.AuthKey,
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

func (n *TSNetNode) Status(ctx context.Context) (Status, error) {
	n.mu.Lock()
	lc := n.client
	srv := n.server
	hostname := n.cfg.Hostname
	n.mu.Unlock()
	if lc == nil || srv == nil {
		return Status{State: StateStarting, DeviceName: hostname}, nil
	}
	st, err := lc.Status(ctx)
	if err != nil {
		return Status{State: StateOffline, DeviceName: hostname, Error: err.Error()}, nil
	}
	out := Status{DeviceName: hostname, AuthURL: st.AuthURL}
	if st.Self != nil {
		out.DeviceName = st.Self.HostName
		if out.DeviceName == "" {
			out.DeviceName = hostname
		}
		out.DeviceID = string(st.Self.ID)
	}
	for _, ip := range st.TailscaleIPs {
		out.IPs = append(out.IPs, ip)
	}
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
	return out, nil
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
	n.mu.Lock()
	lc := n.client
	n.mu.Unlock()
	if lc == nil {
		return nil, nil
	}
	st, err := lc.Status(ctx)
	if err != nil {
		return nil, err
	}
	var peers []Peer
	for _, p := range st.Peer {
		if p == nil || p.ID == "" {
			continue
		}
		peer := Peer{
			NodeID: string(p.ID),
			Name:   peerName(p),
			Online: p.Online,
		}
		peer.IPs = append(peer.IPs, p.TailscaleIPs...)
		peers = append(peers, peer)
	}
	return peers, nil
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

func (m *MockNode) Close() error {
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, ln := range m.Listeners {
		_ = ln.Close()
	}
	return nil
}
