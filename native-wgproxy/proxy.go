package main

import (
	"bufio"
	"context"
	"crypto/subtle"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"
)

// HTTPProxy serves HTTP CONNECT and plain HTTP requests over the userspace WireGuard tunnel.
type HTTPProxy struct {
	tunnel    *WGTunnel
	authValue string // Expected "Basic <base64>" header value; empty disables auth
	verbose   bool
	transport *http.Transport
	server    *http.Server
	listener  net.Listener
}

// NewHTTPProxy binds to listenAddr (e.g. "127.0.0.1:0") and prepares the proxy handler.
func NewHTTPProxy(listenAddr string, tunnel *WGTunnel, authBasicB64 string, verbose bool) (*HTTPProxy, error) {
	ln, err := net.Listen("tcp", listenAddr)
	if err != nil {
		return nil, err
	}

	p := &HTTPProxy{
		tunnel:   tunnel,
		verbose:  verbose,
		listener: ln,
		transport: &http.Transport{
			DialContext:           tunnel.DialContext,
			MaxIdleConns:          64,
			IdleConnTimeout:       60 * time.Second,
			TLSHandshakeTimeout:   15 * time.Second,
			ExpectContinueTimeout: 2 * time.Second,
			DisableCompression:    true,
		},
	}
	if authBasicB64 != "" {
		p.authValue = "Basic " + strings.TrimSpace(authBasicB64)
	}

	p.server = &http.Server{
		Handler:           p,
		ReadHeaderTimeout: 15 * time.Second,
		ReadTimeout:       0,
		WriteTimeout:      0,
		IdleTimeout:       0,
	}
	return p, nil
}

// Addr returns the bound listener address (e.g. "127.0.0.1:41234").
func (p *HTTPProxy) Addr() string {
	return p.listener.Addr().String()
}

// Serve runs the HTTP proxy accept loop until Close is called.
func (p *HTTPProxy) Serve() error {
	err := p.server.Serve(p.listener)
	if err == http.ErrServerClosed {
		return nil
	}
	return err
}

// CloseIdleConnections drops pooled upstream HTTP connections after a network switch.
func (p *HTTPProxy) CloseIdleConnections() {
	if p.transport != nil {
		p.transport.CloseIdleConnections()
	}
}

// Close gracefully closes the listener and idle upstream connections.
func (p *HTTPProxy) Close() {
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	_ = p.server.Shutdown(ctx)
	p.transport.CloseIdleConnections()
}

func (p *HTTPProxy) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if !p.checkAuth(r) {
		w.Header().Set("Proxy-Authenticate", `Basic realm="ytmwg"`)
		http.Error(w, "Proxy Authentication Required", http.StatusProxyAuthRequired)
		return
	}

	if r.Method == http.MethodConnect {
		p.handleConnect(w, r)
		return
	}
	p.handlePlainHTTP(w, r)
}

func (p *HTTPProxy) checkAuth(r *http.Request) bool {
	if p.authValue == "" {
		return true
	}
	got := r.Header.Get("Proxy-Authorization")
	return subtle.ConstantTimeCompare([]byte(got), []byte(p.authValue)) == 1
}

func (p *HTTPProxy) handleConnect(w http.ResponseWriter, r *http.Request) {
	target := r.Host
	if target == "" {
		target = r.URL.Host
	}
	if !strings.Contains(target, ":") {
		target = net.JoinHostPort(target, "443")
	}

	start := time.Now()
	dialCtx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	upstream, err := p.tunnel.DialContext(dialCtx, "tcp", target)
	cancel()
	if err != nil {
		log.Printf("CONNECT %s failed (%dms): %v", target, time.Since(start).Milliseconds(), err)
		http.Error(w, fmt.Sprintf("tunnel dial failed: %v", err), http.StatusBadGateway)
		return
	}
	if p.verbose {
		log.Printf("CONNECT %s -> %v (%dms)", target, upstream.RemoteAddr(), time.Since(start).Milliseconds())
	}

	hj, ok := w.(http.Hijacker)
	if !ok {
		upstream.Close()
		http.Error(w, "hijacking not supported", http.StatusInternalServerError)
		return
	}
	clientConn, clientBuf, err := hj.Hijack()
	if err != nil {
		log.Printf("CONNECT %s hijack failed: %v", target, err)
		upstream.Close()
		return
	}

	// Clear any residual deadlines from http.Server.ReadHeaderTimeout so long audio streams never time out.
	_ = clientConn.SetDeadline(time.Time{})
	_ = upstream.SetDeadline(time.Time{})
	if tc, ok := clientConn.(*net.TCPConn); ok {
		_ = tc.SetNoDelay(true)
	}

	if _, err := clientConn.Write([]byte("HTTP/1.1 200 Connection Established\r\n\r\n")); err != nil {
		log.Printf("CONNECT %s 200 write failed: %v", target, err)
		clientConn.Close()
		upstream.Close()
		return
	}

	upBytes, downBytes, c2uErr, u2cErr := relayBidirectional(clientConn, clientBuf, upstream)
	if p.verbose {
		log.Printf("CONNECT %s closed (%dms, up=%dB, down=%dB, c2u=%v, u2c=%v)",
			target, time.Since(start).Milliseconds(), upBytes, downBytes, c2uErr, u2cErr)
	}
}

func (p *HTTPProxy) handlePlainHTTP(w http.ResponseWriter, r *http.Request) {
	if r.URL.Scheme == "" {
		r.URL.Scheme = "http"
	}
	if r.URL.Host == "" {
		r.URL.Host = r.Host
	}

	outReq := r.Clone(r.Context())
	outReq.RequestURI = ""
	removeHopByHopHeaders(outReq.Header)

	resp, err := p.transport.RoundTrip(outReq)
	if err != nil {
		log.Printf("HTTP %s %s failed: %v", r.Method, r.URL.String(), err)
		http.Error(w, fmt.Sprintf("upstream error: %v", err), http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()

	removeHopByHopHeaders(resp.Header)
	copyHeader(w.Header(), resp.Header)
	w.WriteHeader(resp.StatusCode)
	_, _ = io.Copy(w, resp.Body)
}

func relayBidirectional(client net.Conn, clientBuf *bufio.ReadWriter, upstream net.Conn) (upBytes, downBytes int64, c2uErr, u2cErr error) {
	defer client.Close()
	defer upstream.Close()

	var wg sync.WaitGroup
	wg.Add(2)

	// Client -> Upstream (drain any buffered bytes from Hijack first, then half-close via CloseWrite)
	go func() {
		defer wg.Done()
		var src io.Reader = client
		if clientBuf != nil && clientBuf.Reader.Buffered() > 0 {
			src = io.MultiReader(clientBuf.Reader, client)
		}
		buf := make([]byte, 32*1024)
		upBytes, c2uErr = io.CopyBuffer(upstream, src, buf)
		closeWrite(upstream)
	}()

	// Upstream -> Client (half-close via CloseWrite so buffered streaming bytes finish draining)
	go func() {
		defer wg.Done()
		buf := make([]byte, 32*1024)
		downBytes, u2cErr = io.CopyBuffer(client, upstream, buf)
		closeWrite(client)
	}()

	wg.Wait()
	return upBytes, downBytes, c2uErr, u2cErr
}

func closeWrite(c net.Conn) {
	if cw, ok := c.(interface{ CloseWrite() error }); ok {
		_ = cw.CloseWrite()
	}
}

func copyHeader(dst, src http.Header) {
	for k, vv := range src {
		for _, v := range vv {
			dst.Add(k, v)
		}
	}
}

func removeHopByHopHeaders(h http.Header) {
	if connHdr := h.Get("Connection"); connHdr != "" {
		for _, f := range strings.Split(connHdr, ",") {
			if f = strings.TrimSpace(f); f != "" {
				h.Del(f)
			}
		}
	}
	for _, k := range []string{
		"Connection",
		"Keep-Alive",
		"Proxy-Authenticate",
		"Proxy-Authorization",
		"Proxy-Connection",
		"Te",
		"Trailers",
		"Transfer-Encoding",
		"Upgrade",
	} {
		h.Del(k)
	}
}
