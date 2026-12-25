package main

import (
	"errors"
	"net"
	"net/netip"
	"sync"

	"golang.zx2c4.com/wireguard/conn"
)

// androidUDPBind is a pure-Go conn.Bind implementation for unprivileged Android apps.
// Unlike wireguard-go's Linux StdNetBind, it never calls AF_NETLINK route monitoring
// (which Android SELinux blocks with EACCES) and never requests privileged socket options
// such as IP_PKTINFO, SO_MARK, SO_RCVBUFFORCE, or UDP_GRO.
type androidUDPBind struct {
	mu   sync.Mutex
	ipv4 *net.UDPConn
	ipv6 *net.UDPConn
}

type androidUDPEndpoint struct {
	addrPort netip.AddrPort
}

var (
	_ conn.Bind     = (*androidUDPBind)(nil)
	_ conn.Endpoint = (*androidUDPEndpoint)(nil)
)

func newAndroidUDPBind() conn.Bind {
	return &androidUDPBind{}
}

func (e *androidUDPEndpoint) ClearSrc()           {}
func (e *androidUDPEndpoint) SrcToString() string { return "" }
func (e *androidUDPEndpoint) DstToString() string { return e.addrPort.String() }
func (e *androidUDPEndpoint) DstIP() netip.Addr   { return e.addrPort.Addr() }
func (e *androidUDPEndpoint) SrcIP() netip.Addr   { return netip.Addr{} }
func (e *androidUDPEndpoint) DstToBytes() []byte {
	b, _ := e.addrPort.MarshalBinary()
	return b
}

func (*androidUDPBind) ParseEndpoint(s string) (conn.Endpoint, error) {
	ap, err := netip.ParseAddrPort(s)
	if err != nil {
		return nil, err
	}
	return &androidUDPEndpoint{addrPort: netip.AddrPortFrom(ap.Addr().Unmap(), ap.Port())}, nil
}

func (*androidUDPBind) BatchSize() int {
	return 1
}

func (*androidUDPBind) SetMark(_ uint32) error {
	return nil
}

func (b *androidUDPBind) Open(uport uint16) ([]conn.ReceiveFunc, uint16, error) {
	b.mu.Lock()
	defer b.mu.Unlock()

	if b.ipv4 != nil || b.ipv6 != nil {
		return nil, 0, conn.ErrBindAlreadyOpen
	}

	var fns []conn.ReceiveFunc
	var actualPort uint16

	v4, err4 := net.ListenUDP("udp4", &net.UDPAddr{Port: int(uport)})
	if err4 == nil {
		b.ipv4 = v4
		if la, ok := v4.LocalAddr().(*net.UDPAddr); ok {
			actualPort = uint16(la.Port)
		}
		fns = append(fns, makeReceiveFunc(v4))
	}

	v6Port := int(uport)
	if v6Port == 0 && actualPort != 0 {
		v6Port = int(actualPort)
	}
	v6, err6 := net.ListenUDP("udp6", &net.UDPAddr{Port: v6Port})
	if err6 != nil && uport == 0 && actualPort != 0 {
		// Retry IPv6 on any ephemeral port if the IPv4 port happened to be taken on IPv6.
		v6, err6 = net.ListenUDP("udp6", &net.UDPAddr{Port: 0})
	}
	if err6 == nil {
		b.ipv6 = v6
		if actualPort == 0 {
			if la, ok := v6.LocalAddr().(*net.UDPAddr); ok {
				actualPort = uint16(la.Port)
			}
		}
		fns = append(fns, makeReceiveFunc(v6))
	}

	if len(fns) == 0 {
		if err4 != nil {
			return nil, 0, err4
		}
		return nil, 0, err6
	}

	return fns, actualPort, nil
}

func makeReceiveFunc(c *net.UDPConn) conn.ReceiveFunc {
	return func(packets [][]byte, sizes []int, eps []conn.Endpoint) (int, error) {
		n, addrPort, err := c.ReadFromUDPAddrPort(packets[0])
		if err != nil {
			return 0, err
		}
		sizes[0] = n
		eps[0] = &androidUDPEndpoint{
			addrPort: netip.AddrPortFrom(addrPort.Addr().Unmap(), addrPort.Port()),
		}
		return 1, nil
	}
}

func (b *androidUDPBind) Close() error {
	b.mu.Lock()
	defer b.mu.Unlock()

	var err1, err2 error
	if b.ipv4 != nil {
		err1 = b.ipv4.Close()
		b.ipv4 = nil
	}
	if b.ipv6 != nil {
		err2 = b.ipv6.Close()
		b.ipv6 = nil
	}
	if err1 != nil {
		return err1
	}
	return err2
}

func (b *androidUDPBind) Send(bufs [][]byte, ep conn.Endpoint) error {
	ae, ok := ep.(*androidUDPEndpoint)
	if !ok {
		return conn.ErrWrongEndpointType
	}

	b.mu.Lock()
	v4 := b.ipv4
	v6 := b.ipv6
	b.mu.Unlock()

	target := ae.addrPort
	var c *net.UDPConn
	if target.Addr().Is4() {
		c = v4
	} else {
		c = v6
	}
	if c == nil {
		return errors.New("no UDP socket available for endpoint address family")
	}

	for _, buf := range bufs {
		if _, err := c.WriteToUDPAddrPort(buf, target); err != nil {
			return err
		}
	}
	return nil
}
