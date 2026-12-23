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
	State      State
	AuthURL    string
	DeviceID   string
	DeviceName string
	IPs        []netip.Addr
	Error      string
}

type Peer struct {
	NodeID string
	Name   string
	IPs    []netip.Addr
	Online bool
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

var ErrOffline = errors.New("device offline")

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
