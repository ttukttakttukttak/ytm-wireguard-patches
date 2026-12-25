package main

import (
	"bufio"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"net/netip"
	"strconv"
	"strings"
)

// WGConfig represents a parsed standard WireGuard .conf file (e.g. Surfshark, Mullvad, official WG).
type WGConfig struct {
	PrivateKeyHex       string
	Addresses           []netip.Addr
	DNS                 []netip.Addr
	MTU                 int
	PublicKeyHex        string
	PresharedKeyHex     string
	AllowedIPs          []netip.Prefix
	EndpointHost        string
	EndpointPort        uint16
	PersistentKeepalive int
}

// ParseWGConfig parses a WireGuard INI-style .conf string.
func ParseWGConfig(raw string) (*WGConfig, error) {
	raw = strings.TrimPrefix(raw, "\uFEFF") // Strip optional UTF-8 BOM
	cfg := &WGConfig{
		MTU:                 1280, // Safe default for mobile 4G/5G networks (464XLAT friendly)
		PersistentKeepalive: 25,   // Keep NAT mapping alive on mobile carriers
	}

	section := ""
	hasKeepalive := false
	scanner := bufio.NewScanner(strings.NewReader(raw))
	lineNum := 0

	for scanner.Scan() {
		lineNum++
		line := strings.TrimSpace(scanner.Text())
		// Strip inline comments starting with '#' or ';'
		if idx := strings.IndexAny(line, "#;"); idx >= 0 {
			line = strings.TrimSpace(line[:idx])
		}
		if line == "" {
			continue
		}

		if strings.HasPrefix(line, "[") && strings.HasSuffix(line, "]") {
			section = strings.ToLower(strings.TrimSpace(line[1 : len(line)-1]))
			continue
		}

		eq := strings.IndexByte(line, '=')
		if eq < 0 {
			return nil, fmt.Errorf("line %d: expected key = value", lineNum)
		}
		key := strings.ToLower(strings.TrimSpace(line[:eq]))
		val := strings.TrimSpace(line[eq+1:])

		switch section {
		case "interface":
			switch key {
			case "privatekey":
				h, err := decodeWGKey(val)
				if err != nil {
					return nil, fmt.Errorf("line %d: invalid PrivateKey: %w", lineNum, err)
				}
				cfg.PrivateKeyHex = h
			case "address":
				for _, part := range splitComma(val) {
					addr, err := parseAddrOrPrefix(part)
					if err != nil {
						return nil, fmt.Errorf("line %d: invalid Address %q: %w", lineNum, part, err)
					}
					cfg.Addresses = append(cfg.Addresses, addr)
				}
			case "dns":
				for _, part := range splitComma(val) {
					addr, err := netip.ParseAddr(part)
					if err != nil {
						// Ignore non-IP search domains if present in some configs
						continue
					}
					cfg.DNS = append(cfg.DNS, addr)
				}
			case "mtu":
				mtu, err := strconv.Atoi(val)
				if err != nil || mtu < 576 || mtu > 65535 {
					return nil, fmt.Errorf("line %d: invalid MTU %q", lineNum, val)
				}
				cfg.MTU = mtu
			}

		case "peer":
			switch key {
			case "publickey":
				h, err := decodeWGKey(val)
				if err != nil {
					return nil, fmt.Errorf("line %d: invalid PublicKey: %w", lineNum, err)
				}
				cfg.PublicKeyHex = h
			case "presharedkey":
				h, err := decodeWGKey(val)
				if err != nil {
					return nil, fmt.Errorf("line %d: invalid PresharedKey: %w", lineNum, err)
				}
				cfg.PresharedKeyHex = h
			case "allowedips":
				for _, part := range splitComma(val) {
					pfx, err := netip.ParsePrefix(part)
					if err != nil {
						// Handle bare IP without /32 or /128
						addr, addrErr := netip.ParseAddr(part)
						if addrErr != nil {
							return nil, fmt.Errorf("line %d: invalid AllowedIPs %q: %w", lineNum, part, err)
						}
						pfx = netip.PrefixFrom(addr, addr.BitLen())
					}
					cfg.AllowedIPs = append(cfg.AllowedIPs, pfx)
				}
			case "endpoint":
				host, port, err := splitEndpoint(val)
				if err != nil {
					return nil, fmt.Errorf("line %d: invalid Endpoint %q: %w", lineNum, val, err)
				}
				cfg.EndpointHost = host
				cfg.EndpointPort = port
			case "persistentkeepalive":
				if strings.EqualFold(val, "off") {
					cfg.PersistentKeepalive = 0
					hasKeepalive = true
					break
				}
				ka, err := strconv.Atoi(val)
				if err != nil || ka < 0 || ka > 65535 {
					return nil, fmt.Errorf("line %d: invalid PersistentKeepalive %q", lineNum, val)
				}
				cfg.PersistentKeepalive = ka
				hasKeepalive = true
			}
		}
	}

	if err := scanner.Err(); err != nil {
		return nil, err
	}

	if cfg.PrivateKeyHex == "" {
		return nil, errors.New("missing [Interface] PrivateKey")
	}
	if len(cfg.Addresses) == 0 {
		return nil, errors.New("missing [Interface] Address")
	}
	if cfg.PublicKeyHex == "" {
		return nil, errors.New("missing [Peer] PublicKey")
	}
	if cfg.EndpointHost == "" || cfg.EndpointPort == 0 {
		return nil, errors.New("missing [Peer] Endpoint")
	}
	if len(cfg.AllowedIPs) == 0 {
		cfg.AllowedIPs = []netip.Prefix{
			netip.MustParsePrefix("0.0.0.0/0"),
			netip.MustParsePrefix("::/0"),
		}
	}
	if len(cfg.DNS) == 0 {
		cfg.DNS = []netip.Addr{
			netip.MustParseAddr("1.1.1.1"),
			netip.MustParseAddr("8.8.8.8"),
		}
	}
	_ = hasKeepalive

	return cfg, nil
}

// HasIPv4 reports whether the tunnel interface has an IPv4 address.
func (c *WGConfig) HasIPv4() bool {
	for _, a := range c.Addresses {
		if a.Is4() {
			return true
		}
	}
	return false
}

// HasIPv6 reports whether the tunnel interface has an IPv6 address.
func (c *WGConfig) HasIPv6() bool {
	for _, a := range c.Addresses {
		if a.Is6() {
			return true
		}
	}
	return false
}

// BuildUAPI formats the WireGuard UAPI configuration string using the already-resolved endpoint IP.
func (c *WGConfig) BuildUAPI(resolvedEndpointIP netip.Addr) string {
	var b strings.Builder
	fmt.Fprintf(&b, "private_key=%s\n", c.PrivateKeyHex)
	fmt.Fprintf(&b, "public_key=%s\n", c.PublicKeyHex)
	if c.PresharedKeyHex != "" {
		fmt.Fprintf(&b, "preshared_key=%s\n", c.PresharedKeyHex)
	}
	ep := netip.AddrPortFrom(resolvedEndpointIP.Unmap(), c.EndpointPort)
	fmt.Fprintf(&b, "endpoint=%s\n", ep.String())
	for _, pfx := range c.AllowedIPs {
		fmt.Fprintf(&b, "allowed_ip=%s\n", pfx.Masked().String())
	}
	if c.PersistentKeepalive > 0 {
		fmt.Fprintf(&b, "persistent_keepalive_interval=%d\n", c.PersistentKeepalive)
	}
	return b.String()
}

func decodeWGKey(b64 string) (string, error) {
	raw, err := base64.StdEncoding.DecodeString(strings.TrimSpace(b64))
	if err != nil {
		return "", err
	}
	if len(raw) != 32 {
		return "", fmt.Errorf("expected 32 bytes, got %d", len(raw))
	}
	return hex.EncodeToString(raw), nil
}

func splitComma(s string) []string {
	parts := strings.Split(s, ",")
	out := make([]string, 0, len(parts))
	for _, p := range parts {
		p = strings.TrimSpace(p)
		if p != "" {
			out = append(out, p)
		}
	}
	return out
}

func parseAddrOrPrefix(s string) (netip.Addr, error) {
	if strings.Contains(s, "/") {
		pfx, err := netip.ParsePrefix(s)
		if err != nil {
			return netip.Addr{}, err
		}
		return pfx.Addr().Unmap(), nil
	}
	addr, err := netip.ParseAddr(s)
	if err != nil {
		return netip.Addr{}, err
	}
	return addr.Unmap(), nil
}

func splitEndpoint(ep string) (string, uint16, error) {
	ep = strings.TrimSpace(ep)
	var host, portStr string
	if strings.HasPrefix(ep, "[") {
		closeBracket := strings.IndexByte(ep, ']')
		if closeBracket < 0 || closeBracket+2 >= len(ep) || ep[closeBracket+1] != ':' {
			return "", 0, errors.New("malformed bracketed IPv6 endpoint")
		}
		host = ep[1:closeBracket]
		portStr = ep[closeBracket+2:]
	} else {
		colon := strings.LastIndexByte(ep, ':')
		if colon <= 0 || colon+1 >= len(ep) {
			return "", 0, errors.New("missing :port")
		}
		host = ep[:colon]
		portStr = ep[colon+1:]
	}

	p, err := strconv.Atoi(portStr)
	if err != nil || p < 1 || p > 65535 {
		return "", 0, fmt.Errorf("invalid port %q", portStr)
	}
	return host, uint16(p), nil
}
