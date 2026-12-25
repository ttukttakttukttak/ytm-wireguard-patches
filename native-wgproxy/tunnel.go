package main

import (
	"context"
	"errors"
	"fmt"
	"log"
	"net"
	"net/netip"
	"strings"
	"sync"
	"time"

	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun/netstack"
)

// WGTunnel wraps a userspace wireguard-go device attached to a gVisor netstack TUN.
type WGTunnel struct {
	cfg          *WGConfig
	dev          *device.Device
	tnet         *netstack.Net
	hasIPv4      bool
	hasIPv6      bool
	mu           sync.Mutex
	bootstrapDNS []string
	lastEP       netip.Addr
}

// StartWGTunnel initializes the userspace WireGuard tunnel with no kernel TUN or VpnService.
func StartWGTunnel(cfg *WGConfig, bootstrapDNS []string, verbose bool) (*WGTunnel, error) {
	endpointIP, err := resolveEndpointIP(cfg.EndpointHost, bootstrapDNS)
	if err != nil {
		return nil, fmt.Errorf("failed to resolve WireGuard endpoint %q: %w", cfg.EndpointHost, err)
	}

	// Prefer IPv4-only inside gVisor netstack whenever the tunnel provides an IPv4 address.
	// wireguard-go's netstack always queries AAAA and dials IPv6 FIRST if any IPv6 address is
	// assigned to the TUN, which stalls/cancels connections on IPv4-only egress servers (e.g. OCI
	// VCNs with ULA IPv6 in .conf). IPv6-only tunnels still use IPv6 cleanly.
	hasV4 := cfg.HasIPv4()
	hasV6 := !hasV4 && cfg.HasIPv6()
	tunAddrs := filterAddrsForTunnel(cfg.Addresses, hasV4, hasV6)
	dnsServers := filterDNSForTunnel(cfg.DNS, hasV4, hasV6)
	if len(dnsServers) == 0 {
		if hasV4 {
			dnsServers = []netip.Addr{netip.MustParseAddr("1.1.1.1"), netip.MustParseAddr("8.8.8.8")}
		} else {
			dnsServers = []netip.Addr{netip.MustParseAddr("2606:4700:4700::1111")}
		}
	}

	tunDev, tnet, err := netstack.CreateNetTUN(tunAddrs, dnsServers, cfg.MTU)
	if err != nil {
		return nil, fmt.Errorf("CreateNetTUN failed: %w", err)
	}
	if verbose {
		log.Printf("tunnel netstack ready (addrs=%v, dns=%v, mtu=%d, ipv4=%v, ipv6=%v)",
			tunAddrs, dnsServers, cfg.MTU, hasV4, hasV6)
	}

	logLevel := device.LogLevelError
	if verbose {
		logLevel = device.LogLevelVerbose
	}
	dev := device.NewDevice(tunDev, newAndroidUDPBind(), device.NewLogger(logLevel, "[wg] "))

	uapi := cfg.BuildUAPI(endpointIP)
	if err := dev.IpcSet(uapi); err != nil {
		dev.Close()
		return nil, fmt.Errorf("wireguard IpcSet failed: %w", err)
	}

	if err := dev.Up(); err != nil {
		dev.Close()
		return nil, fmt.Errorf("wireguard Up failed: %w", err)
	}

	dnsCopy := append([]string(nil), bootstrapDNS...)
	return &WGTunnel{
		cfg:          cfg,
		dev:          dev,
		tnet:         tnet,
		hasIPv4:      hasV4,
		hasIPv6:      hasV6,
		bootstrapDNS: dnsCopy,
		lastEP:       endpointIP,
	}, nil
}

// Rebind re-opens the outer WireGuard UDP sockets on the newly active OS network,
// re-resolves the peer endpoint hostname (e.g. OPNsense DDNS / Surfshark), and triggers
// a fresh keepalive/handshake without disturbing the local HTTP proxy listener.
func (t *WGTunnel) Rebind(newBootstrapDNS []string) error {
	t.mu.Lock()
	defer t.mu.Unlock()

	if t.dev == nil {
		return errors.New("tunnel is closed")
	}

	if len(newBootstrapDNS) > 0 {
		t.bootstrapDNS = append([]string(nil), newBootstrapDNS...)
	}

	// 1. Re-open outer UDP sockets on the current active network interface.
	if err := t.dev.BindUpdate(); err != nil {
		return fmt.Errorf("BindUpdate failed: %w", err)
	}

	// 2. Re-resolve peer endpoint hostname (handles DDNS/ISP IP changes or IPv4/IPv6 switches).
	resolvedIP := t.lastEP
	if ip, err := resolveEndpointIP(t.cfg.EndpointHost, t.bootstrapDNS); err == nil {
		resolvedIP = ip
		t.lastEP = ip
	} else {
		log.Printf("endpoint re-resolve for %q failed (%v); keeping %s", t.cfg.EndpointHost, err, resolvedIP)
	}

	// 3. Re-apply peer endpoint & keepalive to trigger an immediate handshake/keepalive on the new socket.
	var b strings.Builder
	fmt.Fprintf(&b, "public_key=%s\n", t.cfg.PublicKeyHex)
	if resolvedIP.IsValid() {
		ep := netip.AddrPortFrom(resolvedIP.Unmap(), t.cfg.EndpointPort)
		fmt.Fprintf(&b, "endpoint=%s\n", ep.String())
	}
	ka := t.cfg.PersistentKeepalive
	if ka <= 0 {
		ka = 25
	}
	fmt.Fprintf(&b, "persistent_keepalive_interval=%d\n", ka)

	if err := t.dev.IpcSet(b.String()); err != nil {
		return fmt.Errorf("peer endpoint refresh failed: %w", err)
	}

	log.Printf("rebound WireGuard UDP socket (endpoint=%s:%d)", resolvedIP.String(), t.cfg.EndpointPort)
	return nil
}

// DialContext dials a TCP address through the WireGuard tunnel, resolving hostnames via in-tunnel DNS.
func (t *WGTunnel) DialContext(ctx context.Context, network, address string) (net.Conn, error) {
	// Force tcp4 whenever IPv4 is active so netstack never stalls on unreachable IPv6 routes.
	dialNet := network
	if dialNet == "tcp" || dialNet == "" {
		if t.hasIPv4 {
			dialNet = "tcp4"
		} else if t.hasIPv6 {
			dialNet = "tcp6"
		} else {
			dialNet = "tcp"
		}
	}
	return t.tnet.DialContext(ctx, dialNet, address)
}

// Close shuts down the WireGuard device and netstack cleanly.
func (t *WGTunnel) Close() {
	t.mu.Lock()
	dev := t.dev
	t.dev = nil
	t.mu.Unlock()
	if dev != nil {
		// Remove peers before closing TUN to avoid receive/close races.
		_ = dev.IpcSet("replace_peers=true\n")
		_ = dev.Down()
		dev.Close()
	}
}

func filterAddrsForTunnel(addrs []netip.Addr, hasV4, hasV6 bool) []netip.Addr {
	out := make([]netip.Addr, 0, len(addrs))
	for _, a := range addrs {
		a = a.Unmap()
		if a.Is4() && hasV4 {
			out = append(out, a)
		} else if a.Is6() && hasV6 {
			out = append(out, a)
		}
	}
	return out
}

func filterDNSForTunnel(dns []netip.Addr, hasV4, hasV6 bool) []netip.Addr {
	out := make([]netip.Addr, 0, len(dns))
	for _, d := range dns {
		d = d.Unmap()
		if d.Is4() && hasV4 {
			out = append(out, d)
		} else if d.Is6() && hasV6 {
			out = append(out, d)
		}
	}
	return out
}

// resolveEndpointIP resolves the WireGuard peer hostname using explicit bootstrap DNS servers
// so it works reliably on Android even with CGO_ENABLED=0 (where /etc/resolv.conf does not exist).
func resolveEndpointIP(host string, bootstrapDNS []string) (netip.Addr, error) {
	if addr, err := netip.ParseAddr(host); err == nil {
		return addr.Unmap(), nil
	}

	// Build candidate DNS servers: caller-provided Android link DNS first, then public fallbacks.
	servers := make([]string, 0, len(bootstrapDNS)+4)
	seen := make(map[string]struct{})
	addServer := func(s string) {
		s = strings.TrimSpace(s)
		if s == "" {
			return
		}
		if _, err := netip.ParseAddr(s); err == nil {
			s = net.JoinHostPort(s, "53")
		}
		if _, ok := seen[s]; !ok {
			seen[s] = struct{}{}
			servers = append(servers, s)
		}
	}
	for _, s := range bootstrapDNS {
		addServer(s)
	}
	addServer("1.1.1.1:53")
	addServer("8.8.8.8:53")
	addServer("9.9.9.9:53")

	var lastErr error
	for _, server := range servers {
		resolver := &net.Resolver{
			PreferGo: true,
			Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
				d := net.Dialer{Timeout: 3 * time.Second}
				return d.DialContext(ctx, network, server)
			},
		}
		ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
		ips, err := resolver.LookupNetIP(ctx, "ip4", host)
		if err != nil || len(ips) == 0 {
			ips, err = resolver.LookupNetIP(ctx, "ip", host)
		}
		cancel()
		if err == nil && len(ips) > 0 {
			return ips[0].Unmap(), nil
		}
		lastErr = err
	}

	// Final fallback: system default resolver (works on desktop OSes).
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	if ips, err := net.DefaultResolver.LookupNetIP(ctx, "ip", host); err == nil && len(ips) > 0 {
		return ips[0].Unmap(), nil
	} else if lastErr == nil {
		lastErr = err
	}

	if lastErr == nil {
		lastErr = errors.New("no IP records returned")
	}
	return netip.Addr{}, lastErr
}
