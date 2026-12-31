package tailnet

import (
	"context"
	"net/netip"
	"sort"
	"strings"

	"github.com/sagernet/tailscale/ipn/ipnstate"
	"github.com/sagernet/tailscale/tailcfg"
)

type DNSResolver struct {
	Addr            string       `json:"addr"`
	Tailnet         bool         `json:"tailnet"`
	Bootstrap       []netip.Addr `json:"bootstrap"`
	UseWithExitNode bool         `json:"useWithExitNode"`
}

type DNSRoute struct {
	Domain    string        `json:"domain"`
	Resolvers []DNSResolver `json:"resolvers"`
}

type TailnetDNSConfig struct {
	Available      bool       `json:"available"`
	ControlURL     string     `json:"controlURL"`
	Tailnet        string     `json:"tailnet"`
	SelfUser       string     `json:"selfUser"`
	MagicDNS       bool       `json:"magicDNS"`
	MagicDNSSuffix string     `json:"magicDNSSuffix"`
	Routes         []DNSRoute `json:"routes"`
	SearchDomains  []string   `json:"searchDomains"`
}

// TailnetDNSConfig returns the tailnet DNS settings when Tailscale is healthy.
func (n *TSNetNode) TailnetDNSConfig(ctx context.Context) (TailnetDNSConfig, error) {
	n.mu.Lock()
	fn := n.dnsConfigFunc
	lc := n.client
	n.mu.Unlock()
	if fn != nil {
		return fn(ctx)
	}
	if lc == nil {
		return TailnetDNSConfig{}, ErrSignedOut
	}
	status, err := n.fetchStatus(ctx)
	if err != nil || status.BackendState != "Running" || status.CurrentTailnet == nil {
		return TailnetDNSConfig{Available: false}, nil
	}
	prefs, err := n.fetchPrefs(ctx)
	if err != nil || prefs == nil || !prefs.WantRunning {
		return TailnetDNSConfig{Available: false}, nil
	}
	cfg, err := lc.DNSConfig(ctx)
	if err != nil || cfg == nil {
		return TailnetDNSConfig{Available: false}, nil
	}
	control := prefs.ControlURL
	if control == "" {
		control = "https://controlplane.tailscale.com"
	}
	return dnsConfigFromTailscale(cfg, control, status, magicDNSSuffix(status)), nil
}

func dnsConfigFromTailscale(cfg *tailcfg.DNSConfig, controlURL string, status *ipnstate.Status, magicSuffix string) TailnetDNSConfig {
	control := strings.TrimSpace(controlURL)
	if control == "" {
		control = "https://controlplane.tailscale.com"
	}
	tailnetName := ""
	user := ""
	if status != nil {
		if status.CurrentTailnet != nil {
			tailnetName = status.CurrentTailnet.Name
		}
		if status.Self != nil && status.Self.UserID != 0 {
			user = "userid:" + userIDString(status.Self.UserID)
			if profile, ok := status.User[status.Self.UserID]; ok && profile.LoginName != "" {
				user = profile.LoginName
			}
		}
	}
	out := TailnetDNSConfig{
		Available:      true,
		ControlURL:     control,
		Tailnet:        tailnetName,
		SelfUser:       user,
		MagicDNS:       cfg.Proxied,
		MagicDNSSuffix: strings.Trim(magicSuffix, "."),
		SearchDomains:  append([]string{}, cfg.Domains...),
		Routes:         make([]DNSRoute, 0, len(cfg.Routes)),
	}
	ranges := tailnetPrefixes(status)
	domains := make([]string, 0, len(cfg.Routes))
	for domain := range cfg.Routes {
		domains = append(domains, domain)
	}
	sort.Strings(domains)
	for _, domain := range domains {
		route := DNSRoute{Domain: domain, Resolvers: make([]DNSResolver, 0, len(cfg.Routes[domain]))}
		for _, server := range cfg.Routes[domain] {
			entry := DNSResolver{Bootstrap: []netip.Addr{}}
			if server != nil {
				entry = DNSResolver{
					Addr:            server.Addr,
					Tailnet:         resolverOnTailnet(server.Addr, ranges),
					Bootstrap:       append([]netip.Addr{}, server.BootstrapResolution...),
					UseWithExitNode: server.UseWithExitNode,
				}
				sort.Slice(entry.Bootstrap, func(i, j int) bool { return entry.Bootstrap[i].Less(entry.Bootstrap[j]) })
			}
			route.Resolvers = append(route.Resolvers, entry)
		}
		out.Routes = append(out.Routes, route)
	}
	return out
}

func userIDString(id tailcfg.UserID) string {
	if id == 0 {
		return "0"
	}
	var digits [20]byte
	i := len(digits)
	for id > 0 {
		i--
		digits[i] = byte('0' + id%10)
		id /= 10
	}
	return string(digits[i:])
}

func tailnetPrefixes(status *ipnstate.Status) []netip.Prefix {
	if status == nil {
		return nil
	}
	seen := map[netip.Prefix]bool{}
	var out []netip.Prefix
	add := func(p netip.Prefix) {
		if !p.IsValid() || !p.Addr().Is4() {
			return
		}
		p = p.Masked()
		if seen[p] {
			return
		}
		seen[p] = true
		out = append(out, p)
	}
	add(netip.MustParsePrefix("100.64.0.0/10"))
	for _, peer := range status.Peer {
		if peer == nil {
			continue
		}
		for _, ip := range peer.TailscaleIPs {
			if ip.Is4() {
				add(netip.PrefixFrom(ip, 32))
			}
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
	return out
}

func resolverOnTailnet(addr string, ranges []netip.Prefix) bool {
	raw := strings.TrimSpace(addr)
	if raw == "" || strings.Contains(raw, "://") {
		return false
	}
	var ip netip.Addr
	if parsed, err := netip.ParseAddr(raw); err == nil {
		ip = parsed
	} else if host, port, err := strings.Cut(raw, ":"); err && host != "" && port != "" {
		if parsed, err := netip.ParseAddr(host); err == nil {
			ip = parsed
		}
	}
	if !ip.IsValid() || ip.Zone() != "" || !ip.Is4() {
		return false
	}
	for _, prefix := range ranges {
		if prefix.Contains(ip) {
			return true
		}
	}
	return false
}
