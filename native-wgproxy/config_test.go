package main

import (
	"net/netip"
	"strings"
	"testing"
)

func TestParseSurfsharkConf(t *testing.T) {
	sample := `
[Interface]
PrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
Address = 10.14.0.2/16
DNS = 162.252.172.57, 149.154.159.92

[Peer]
PublicKey = BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=
AllowedIPs = 0.0.0.0/0
Endpoint = jp-tok.prod.surfshark.com:51820
`
	cfg, err := ParseWGConfig(sample)
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if len(cfg.PrivateKeyHex) != 64 {
		t.Fatalf("expected 64 hex chars for private key, got %d", len(cfg.PrivateKeyHex))
	}
	if len(cfg.PublicKeyHex) != 64 {
		t.Fatalf("expected 64 hex chars for public key, got %d", len(cfg.PublicKeyHex))
	}
	if !cfg.HasIPv4() || cfg.HasIPv6() {
		t.Fatalf("expected IPv4-only tunnel, got v4=%v v6=%v", cfg.HasIPv4(), cfg.HasIPv6())
	}
	if cfg.EndpointHost != "jp-tok.prod.surfshark.com" || cfg.EndpointPort != 51820 {
		t.Fatalf("unexpected endpoint: %s:%d", cfg.EndpointHost, cfg.EndpointPort)
	}
	if len(cfg.DNS) != 2 || cfg.DNS[0].String() != "162.252.172.57" {
		t.Fatalf("unexpected DNS: %v", cfg.DNS)
	}
	if cfg.PersistentKeepalive != 25 {
		t.Fatalf("expected default keepalive 25, got %d", cfg.PersistentKeepalive)
	}

	uapi := cfg.BuildUAPI(netip.MustParseAddr("103.1.2.3"))
	if !strings.Contains(uapi, "endpoint=103.1.2.3:51820\n") {
		t.Fatalf("unexpected UAPI output:\n%s", uapi)
	}
	if !strings.Contains(uapi, "allowed_ip=0.0.0.0/0\n") {
		t.Fatalf("missing allowed_ip in UAPI:\n%s", uapi)
	}
}

func TestParseDualStackAndIPv6Endpoint(t *testing.T) {
	sample := `
[Interface]
PrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
Address = 10.66.66.2/32, fd42:42:42::2/128
DNS = 1.1.1.1, 2606:4700:4700::1111
MTU = 1380

[Peer]
PublicKey = BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=
PresharedKey = CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC=
AllowedIPs = 0.0.0.0/0, ::/0
Endpoint = [2001:db8::1]:51820
PersistentKeepalive = 15
`
	cfg, err := ParseWGConfig(sample)
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if !cfg.HasIPv4() || !cfg.HasIPv6() {
		t.Fatalf("expected dual-stack, got v4=%v v6=%v", cfg.HasIPv4(), cfg.HasIPv6())
	}
	if cfg.MTU != 1380 {
		t.Fatalf("expected MTU 1380, got %d", cfg.MTU)
	}
	if cfg.PresharedKeyHex == "" {
		t.Fatalf("expected PresharedKeyHex")
	}
	if cfg.EndpointHost != "2001:db8::1" || cfg.EndpointPort != 51820 {
		t.Fatalf("unexpected IPv6 endpoint: %s:%d", cfg.EndpointHost, cfg.EndpointPort)
	}
}
