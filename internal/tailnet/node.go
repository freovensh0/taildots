package tailnet

import (
	"context"
	"errors"
	"net"
	"net/netip"
)

type State string

const (
	StateStarting   State = "starting"
	StateNeedsLogin State = "needs_login"
	StateConnecting State = "connecting"
	StateRunning    State = "running"
	StateOffline    State = "offline_error"
	StateStopped    State = "stopped"
)

type Status struct {
	State          State
	AuthURL        string
	DeviceID       string
	DeviceName     string
	IPs            []netip.Addr
	Error          string
	MagicDNSSuffix string
	TailnetRanges  []string
}

type Peer struct {
	NodeID         string       `json:"node_id"`
	Name           string       `json:"name"`
	IPs            []netip.Addr `json:"ips"`
	Online         bool         `json:"online"`
	ExitNodeOption bool         `json:"exit_node_option"`
	ExitNode       bool         `json:"exit_node"`
}

type LoopbackEndpoint struct {
	Address  string `json:"address"`
	Username string `json:"username"`
	Password string `json:"password"`
}

type TailnetStatus struct {
	State             State    `json:"state"`
	SignedIn          bool     `json:"signed_in"`
	DeviceName        string   `json:"device_name,omitempty"`
	MagicDNSSuffix    string   `json:"magic_dns_suffix"`
	Ranges            []string `json:"ranges"`
	Peers             []Peer   `json:"peers"`
	CurrentExitNodeID string   `json:"current_exit_node_id,omitempty"`
	ControlURL        string   `json:"control_url,omitempty"`
	Error             string   `json:"error,omitempty"`
}

var (
	ErrOffline             = errors.New("device offline")
	ErrSignedOut           = errors.New("Tailscale is not signed in. Sign in from Settings.")
	ErrExitNodeOffline     = errors.New("The selected Tailscale exit node is offline.")
	ErrExitNodeMissing     = errors.New("The selected Tailscale exit node is no longer available.")
	ErrExitNodeNotExit     = errors.New("The selected device is no longer an exit node.")
	ErrLoopbackUnavailable = errors.New("The Tailscale bridge couldn't be started. Try again.")
)

type RouteCapability interface {
	Loopback(ctx context.Context) (LoopbackEndpoint, error)
	TailnetStatus(ctx context.Context) (TailnetStatus, error)
	TailnetDNSConfig(ctx context.Context) (TailnetDNSConfig, error)
	SetExitNode(ctx context.Context, nodeID string) error
	ClearExitNode(ctx context.Context) error
}

type Node interface {
	Start(ctx context.Context) error
	Status(ctx context.Context) (Status, error)
	WhoIs(ctx context.Context, remoteAddr string) (nodeID, name string, err error)
	Peers(ctx context.Context) ([]Peer, error)
	Listen(port int) (net.Listener, error)
	Dial(ctx context.Context, nodeID string) (net.Conn, error)
	DialAddr(ctx context.Context, addr string) (net.Conn, error)
	Close() error
}

type Resolver struct {
	mu    map[string]Peer
	order []string
}

func NewResolver() *Resolver {
	return &Resolver{mu: map[string]Peer{}}
}

func (r *Resolver) Set(peers []Peer) {
	next := map[string]Peer{}
	for _, p := range peers {
		next[p.NodeID] = p
	}
	for id, p := range r.mu {
		if _, ok := next[id]; !ok {
			p.Online = false
			next[id] = p
		}
	}
	r.mu = next
}

func (r *Resolver) Get(nodeID string) (Peer, bool) {
	p, ok := r.mu[nodeID]
	return p, ok
}

func (r *Resolver) FirstIP(nodeID string) (netip.Addr, bool) {
	p, ok := r.mu[nodeID]
	if !ok || len(p.IPs) == 0 {
		return netip.Addr{}, false
	}
	return p.IPs[0], true
}
