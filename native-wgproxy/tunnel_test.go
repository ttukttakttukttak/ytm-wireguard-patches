package main

import (
	"crypto/rand"
	"encoding/base64"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"testing"
	"time"

	"golang.org/x/crypto/curve25519"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun/netstack"
)

func generateWGKeyPair(t *testing.T) (privB64, pubB64 string) {
	t.Helper()
	var priv [32]byte
	if _, err := rand.Read(priv[:]); err != nil {
		t.Fatal(err)
	}
	priv[0] &= 248
	priv[31] = (priv[31] & 127) | 64
	pub, err := curve25519.X25519(priv[:], curve25519.Basepoint)
	if err != nil {
		t.Fatal(err)
	}
	return base64.StdEncoding.EncodeToString(priv[:]), base64.StdEncoding.EncodeToString(pub)
}

func TestAndroidUDPBindEndToEndProxy(t *testing.T) {
	serverPriv, serverPub := generateWGKeyPair(t)
	clientPriv, clientPub := generateWGKeyPair(t)

	// Start mock WireGuard peer server using androidUDPBind + netstack.
	srvTun, srvNet, err := netstack.CreateNetTUN(
		[]netip.Addr{netip.MustParseAddr("10.99.0.1")},
		[]netip.Addr{netip.MustParseAddr("1.1.1.1")},
		1280,
	)
	if err != nil {
		t.Fatalf("server CreateNetTUN: %v", err)
	}
	srvBind := newAndroidUDPBind()
	srvDev := device.NewDevice(srvTun, srvBind, device.NewLogger(device.LogLevelError, "[srv] "))
	defer srvDev.Close()

	srvPrivHex, _ := decodeWGKey(serverPriv)
	cliPubHex, _ := decodeWGKey(clientPub)
	srvUAPI := fmt.Sprintf("private_key=%s\nlisten_port=0\npublic_key=%s\nallowed_ip=10.99.0.2/32\n", srvPrivHex, cliPubHex)
	if err := srvDev.IpcSet(srvUAPI); err != nil {
		t.Fatalf("server IpcSet: %v", err)
	}
	if err := srvDev.Up(); err != nil {
		t.Fatalf("server Up: %v", err)
	}

	// Read server's bound UDP port via androidUDPBind.
	srvPort := srvBind.(*androidUDPBind).ipv4.LocalAddr().(*net.UDPAddr).Port

	// Serve HTTP inside the mock WireGuard server's netstack at 10.99.0.1:8080.
	ln, err := srvNet.ListenTCPAddrPort(netip.MustParseAddrPort("10.99.0.1:8080"))
	if err != nil {
		t.Fatalf("server netstack listen: %v", err)
	}
	defer ln.Close()
	go http.Serve(ln, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = io.WriteString(w, "hello-from-wireguard")
	}))

	// Include a ULA IPv6 address alongside IPv4 (common in OCI/wg-easy configs) to verify
	// that StartWGTunnel forces IPv4-only inside netstack when IPv4 is present.
	rawConf := fmt.Sprintf(`
[Interface]
PrivateKey = %s
Address = 10.99.0.2/24, fd42:42:42::2/128
DNS = 1.1.1.1, 2606:4700:4700::1111

[Peer]
PublicKey = %s
AllowedIPs = 0.0.0.0/0, ::/0
Endpoint = 127.0.0.1:%d
`, clientPriv, serverPub, srvPort)

	cfg, err := ParseWGConfig(rawConf)
	if err != nil {
		t.Fatalf("ParseWGConfig: %v", err)
	}
	tunnel, err := StartWGTunnel(cfg, nil, true)
	if err != nil {
		t.Fatalf("StartWGTunnel: %v", err)
	}
	defer tunnel.Close()
	if !tunnel.hasIPv4 || tunnel.hasIPv6 {
		t.Fatalf("expected IPv4-only netstack mode when IPv4 is present, got hasIPv4=%v hasIPv6=%v", tunnel.hasIPv4, tunnel.hasIPv6)
	}

	authB64 := base64.StdEncoding.EncodeToString([]byte("ytmwg:secret"))
	proxy, err := NewHTTPProxy("127.0.0.1:0", tunnel, authB64, true)
	if err != nil {
		t.Fatalf("NewHTTPProxy: %v", err)
	}
	defer proxy.Close()
	go proxy.Serve()

	proxyURL, _ := url.Parse("http://ytmwg:secret@" + proxy.Addr())
	httpClient := &http.Client{
		Timeout:   5 * time.Second,
		Transport: &http.Transport{Proxy: http.ProxyURL(proxyURL)},
	}
	resp, err := httpClient.Get("http://10.99.0.1:8080/ping")
	if err != nil {
		t.Fatalf("HTTP GET via WireGuard proxy failed: %v", err)
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	if string(body) != "hello-from-wireguard" {
		t.Fatalf("unexpected body: %q", string(body))
	}

	// Simulate a Wi-Fi <-> 5G network switch via Rebind() and verify the same local HTTP proxy
	// keeps routing traffic seamlessly without restarting the proxy listener.
	if err := tunnel.Rebind([]string{"1.1.1.1"}); err != nil {
		t.Fatalf("tunnel.Rebind failed: %v", err)
	}
	proxy.CloseIdleConnections()

	resp2, err := httpClient.Get("http://10.99.0.1:8080/after-rebind")
	if err != nil {
		t.Fatalf("HTTP GET after Rebind failed: %v", err)
	}
	defer resp2.Body.Close()
	body2, _ := io.ReadAll(resp2.Body)
	if string(body2) != "hello-from-wireguard" {
		t.Fatalf("unexpected body after Rebind: %q", string(body2))
	}

	// Verify HTTP CONNECT tunnel with half-close and deadline clearing works cleanly.
	rawConn, err := net.DialTimeout("tcp", proxy.Addr(), 3*time.Second)
	if err != nil {
		t.Fatalf("dial proxy for CONNECT: %v", err)
	}
	defer rawConn.Close()
	connectReq := fmt.Sprintf("CONNECT 10.99.0.1:8080 HTTP/1.1\r\nHost: 10.99.0.1:8080\r\nProxy-Authorization: Basic %s\r\n\r\n", authB64)
	if _, err := io.WriteString(rawConn, connectReq); err != nil {
		t.Fatalf("write CONNECT: %v", err)
	}
	hdrBuf := make([]byte, 128)
	n, err := rawConn.Read(hdrBuf)
	if err != nil || n == 0 {
		t.Fatalf("read CONNECT response: n=%d err=%v", n, err)
	}
	if _, err := io.WriteString(rawConn, "GET /via-connect HTTP/1.1\r\nHost: 10.99.0.1:8080\r\nConnection: close\r\n\r\n"); err != nil {
		t.Fatalf("write inner GET: %v", err)
	}
	if tc, ok := rawConn.(*net.TCPConn); ok {
		_ = tc.CloseWrite()
	}
	connectResp, err := io.ReadAll(rawConn)
	if err != nil {
		t.Fatalf("read inner GET response after half-close: %v", err)
	}
	if len(connectResp) == 0 || !containsBytes(connectResp, "hello-from-wireguard") {
		t.Fatalf("unexpected CONNECT tunneled response: %q", string(connectResp))
	}
}

func containsBytes(b []byte, sub string) bool {
	return len(b) >= len(sub) && string(b[len(b)-len(sub):]) == sub
}
