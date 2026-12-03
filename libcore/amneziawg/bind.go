package amneziawg

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"strconv"
	"sync"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/sagernet/sing-box/common/dialer"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

var _ conn.Bind = (*protectedBind)(nil)

// Use sing-box's dialer (including VpnService socket protection) for the
// outer UDP socket. The inner TCP and UDP flows live on the userspace stack.
type protectedBind struct {
	ctx    context.Context
	dialer N.Dialer
	mu     sync.Mutex
	socket net.PacketConn
}

func (b *protectedBind) Open(port uint16) ([]conn.ReceiveFunc, uint16, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.socket != nil {
		return nil, 0, conn.ErrBindAlreadyOpen
	}

	var socket net.PacketConn
	var err error
	if listener, ok := b.dialer.(dialer.UDPListener); ok {
		control, _ := listener.UDPListenerControl()
		config := net.ListenConfig{Control: control}
		socket, err = config.ListenPacket(b.ctx, "udp", ":"+strconv.Itoa(int(port)))
	} else {
		socket, err = b.dialer.ListenPacket(b.ctx, M.Socksaddr{Addr: netip.IPv4Unspecified()})
	}
	if err != nil {
		return nil, 0, err
	}
	b.socket = socket
	receive := func(packets [][]byte, sizes []int, endpoints []conn.Endpoint) (int, error) {
		n, from, err := socket.ReadFrom(packets[0])
		if err != nil {
			return 0, err
		}
		address := M.SocksaddrFromNet(from).Unwrap()
		if !address.IsIP() {
			return 0, nil
		}
		sizes[0] = n
		endpoints[0] = &conn.StdNetEndpoint{AddrPort: address.AddrPort()}
		return 1, nil
	}
	return []conn.ReceiveFunc{receive}, M.SocksaddrFromNet(socket.LocalAddr()).Port, nil
}

func (b *protectedBind) Close() error {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.socket == nil {
		return nil
	}
	err := b.socket.Close()
	b.socket = nil
	if errors.Is(err, net.ErrClosed) {
		return nil
	}
	return err
}

func (b *protectedBind) Send(packets [][]byte, endpoint conn.Endpoint) error {
	remote, ok := endpoint.(*conn.StdNetEndpoint)
	if !ok {
		return conn.ErrWrongEndpointType
	}
	b.mu.Lock()
	socket := b.socket
	b.mu.Unlock()
	if socket == nil {
		return net.ErrClosed
	}
	address := net.UDPAddrFromAddrPort(remote.AddrPort)
	for _, packet := range packets {
		if _, err := socket.WriteTo(packet, address); err != nil {
			return err
		}
	}
	return nil
}

func (*protectedBind) ParseEndpoint(address string) (conn.Endpoint, error) {
	parsed, err := netip.ParseAddrPort(address)
	if err != nil {
		return nil, err
	}
	return &conn.StdNetEndpoint{AddrPort: parsed}, nil
}

func (*protectedBind) SetMark(uint32) error { return nil } // applied by sing-box's dialer
func (*protectedBind) BatchSize() int       { return 1 }
