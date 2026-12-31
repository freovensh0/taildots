package tailnet

import (
	"net/netip"
	"testing"

	"github.com/sagernet/tailscale/ipn/ipnstate"
	"github.com/sagernet/tailscale/tailcfg"
	"github.com/sagernet/tailscale/types/dnstype"
)

func TestDNSConfigFromTailscaleKeepsRoutesAndAvailability(t *testing.T) {
	cfg := &tailcfg.DNSConfig{
		Proxied: true,
		Domains: []string{"corp.example"},
		Routes: map[string][]*dnstype.Resolver{
			"corp.example": {{Addr: "100.64.0.2:53"}},
			"empty.test":   nil,
		},
	}
	out := dnsConfigFromTailscale(cfg, "https://hs.example/base", nil, "example.ts.net.")
	if !out.Available || out.ControlURL != "https://hs.example/base" || out.MagicDNSSuffix != "example.ts.net" {
		t.Fatalf("config = %+v", out)
	}
	if len(out.Routes) != 2 || out.Routes[0].Domain != "corp.example" || out.Routes[1].Domain != "empty.test" {
		t.Fatalf("routes = %+v", out.Routes)
	}
	if out.Routes[0].Resolvers[0].Addr != "100.64.0.2:53" || len(out.Routes[1].Resolvers) != 0 {
		t.Fatalf("resolvers = %+v", out.Routes)
	}
}

func TestDNSConfigFromTailscaleMarksTailnetResolversAndIdentity(t *testing.T) {
	status := &ipnstate.Status{
		CurrentTailnet: &ipnstate.TailnetStatus{Name: "example.com", MagicDNSSuffix: "example.ts.net"},
		Self:           &ipnstate.PeerStatus{TailscaleIPs: []netip.Addr{netip.MustParseAddr("100.64.0.1")}, UserID: 42},
		User: map[tailcfg.UserID]tailcfg.UserProfile{
			42: {ID: 42, LoginName: "me@example.com"},
		},
	}
	cfg := &tailcfg.DNSConfig{
		Proxied: true,
		Routes: map[string][]*dnstype.Resolver{
			"corp.example": {{Addr: "100.64.0.2:53"}, {Addr: "192.0.2.53"}},
			"bad.example":  {{Addr: "2001:db8::53"}},
		},
	}
	out := dnsConfigFromTailscale(cfg, "", status, magicDNSSuffix(status))
	if out.Tailnet != "example.com" || out.SelfUser != "me@example.com" || out.MagicDNSSuffix != "example.ts.net" {
		t.Fatalf("identity = %+v", out)
	}
	if out.ControlURL != "https://controlplane.tailscale.com" {
		t.Fatalf("control = %q", out.ControlURL)
	}
	byDomain := map[string][]DNSResolver{}
	for _, route := range out.Routes {
		byDomain[route.Domain] = route.Resolvers
	}
	resolvers := byDomain["corp.example"]
	if len(resolvers) != 2 || !resolvers[0].Tailnet || resolvers[1].Tailnet || resolvers[0].UseWithExitNode {
		t.Fatalf("resolver flags = %+v", resolvers)
	}
	if byDomain["bad.example"][0].Tailnet {
		t.Fatalf("ipv6 resolver marked tailnet: %+v", byDomain["bad.example"])
	}
}
