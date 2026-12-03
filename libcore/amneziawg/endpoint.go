package amneziawg

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	awgtun "github.com/amnezia-vpn/amneziawg-go/v3/tun"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/endpoint"
	"github.com/sagernet/sing-box/common/dialer"
	"github.com/sagernet/sing-box/common/iponly"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/transport/wireguard"
	"github.com/sagernet/sing/common/bufio"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/service"
)

const endpointType = "amneziawg"

func RegisterEndpoint(registry *endpoint.Registry) {
	endpoint.Register[Options](registry, endpointType, newEndpoint)
}

var (
	_ adapter.Endpoint                   = (*awgEndpoint)(nil)
	_ adapter.InterfaceUpdateListener    = (*awgEndpoint)(nil)
	_ dialer.PacketDialerWithDestination = (*awgEndpoint)(nil)
)

// Only the event type differs between the two engines' userspace TUN APIs.
// The stack is entirely in-process; this does not allocate another OS TUN.
type stackDevice struct {
	wireguard.Device
	events chan awgtun.Event
}

func (d *stackDevice) Events() <-chan awgtun.Event { return d.events }

func (d *stackDevice) Close() error {
	close(d.events)
	return d.Device.Close()
}

type awgEndpoint struct {
	endpoint.Adapter
	ctx          context.Context
	logger       log.ContextLogger
	dns          adapter.DNSRouter
	dialer       N.Dialer
	options      Options
	config       string
	peers        []peerConfig
	resolvePeers bool
	stack        wireguard.Device
	device       *device.Device
	mu           sync.Mutex
	ready        atomic.Bool
}

func newEndpoint(ctx context.Context, _ adapter.Router, logger log.ContextLogger, tag string, options Options) (adapter.Endpoint, error) {
	config, err := deviceConfig(options)
	if err != nil {
		return nil, err
	}
	if options.MTU == 0 {
		options.MTU = 1280
	}
	ep := &awgEndpoint{
		Adapter: endpoint.NewAdapterWithDialerOptions(endpointType, tag, []string{N.NetworkTCP, N.NetworkUDP}, options.DialerOptions),
		ctx:     ctx,
		logger:  logger,
		dns:     service.FromContext[adapter.DNSRouter](ctx),
		options: options,
		config:  config,
	}
	for _, peer := range options.Peers {
		parsed, err := newPeerConfig(peer)
		if err != nil {
			return nil, err
		}
		ep.resolvePeers = ep.resolvePeers || parsed.endpoint.IsDomain()
		ep.peers = append(ep.peers, parsed)
	}
	ep.dialer, err = dialer.NewWithOptions(dialer.Options{
		Context:          ctx,
		Options:          options.DialerOptions,
		RemoteIsDomain:   ep.resolvePeers,
		ResolverOnDetour: true,
	})
	if err != nil {
		return nil, err
	}
	return ep, nil
}

func (e *awgEndpoint) peerEndpoint(ctx context.Context, peer peerConfig) (netip.AddrPort, error) {
	destination := peer.endpoint
	if destination.IsIP() {
		return destination.AddrPort(), nil
	}
	query := adapter.DNSQueryOptions{}
	if resolver, ok := e.dialer.(dialer.ResolveDialer); ok {
		query = resolver.QueryOptions()
	}
	addresses, err := e.dns.Lookup(ctx, destination.Fqdn, query)
	if err != nil {
		return netip.AddrPort{}, err
	}
	if len(addresses) == 0 {
		return netip.AddrPort{}, errors.New("AmneziaWG peer did not resolve")
	}
	return netip.AddrPortFrom(addresses[0].Unmap(), destination.Port), nil
}

func (e *awgEndpoint) Start(stage adapter.StartStage, scope *adapter.Scope) error {
	switch stage {
	case adapter.StartStateInitialize:
		scope.Add(e.close)
	case adapter.StartStateStart:
		if !e.resolvePeers {
			return e.start()
		}
	case adapter.StartStatePostStart:
		if e.resolvePeers {
			return e.start()
		}
	}
	return nil
}

func (e *awgEndpoint) start() error {
	ctx, cancel := context.WithTimeout(e.ctx, 10*time.Second)
	defer cancel()
	var config strings.Builder
	config.WriteString(e.config)
	for _, peer := range e.peers {
		address, err := e.peerEndpoint(ctx, peer)
		if err != nil {
			return fmt.Errorf("resolve AmneziaWG peer: %w", err)
		}
		config.WriteString(peer.ipc)
		fmt.Fprintln(&config, "endpoint="+address.String())
	}
	stack, err := wireguard.NewDevice(wireguard.DeviceOptions{
		Context: e.ctx,
		MTU:     e.options.MTU,
		Address: e.options.Address,
	})
	if err != nil {
		return fmt.Errorf("create AmneziaWG userspace stack: %w", err)
	}
	tun := &stackDevice{Device: stack, events: make(chan awgtun.Event)}
	bind := &protectedBind{ctx: e.ctx, dialer: e.dialer}
	// UAPI diagnostics can contain configuration values. Do not send them to
	// the service log or include them in an error surfaced by Android.
	engine := device.NewDevice(tun, bind, device.NewLogger(device.LogLevelSilent, ""))
	if err := engine.IpcSet(config.String()); err != nil {
		engine.Close()
		return errors.New("AmneziaWG rejected the tunnel configuration")
	}
	if err := engine.Up(); err != nil {
		engine.Close()
		return fmt.Errorf("start AmneziaWG: %w", err)
	}
	e.mu.Lock()
	e.stack = stack
	e.device = engine
	e.ready.Store(true)
	e.mu.Unlock()
	return nil
}

func (e *awgEndpoint) close() error {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.ready.Store(false)
	if e.device != nil {
		e.device.Close()
		e.device = nil
	}
	return nil
}

func (e *awgEndpoint) InterfaceUpdated(ctx context.Context) {
	if e.ready.Load() {
		go e.updateBind(ctx)
	}
}

func (e *awgEndpoint) updateBind(ctx context.Context) {
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	var config strings.Builder
	for _, peer := range e.peers {
		if !peer.endpoint.IsDomain() {
			continue
		}
		if address, err := e.peerEndpoint(ctx, peer); err == nil {
			fmt.Fprintf(&config, "public_key=%s\nupdate_only=true\nendpoint=%s\n", peer.key, address)
		}
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.device == nil {
		return
	}
	if config.Len() != 0 && e.device.IpcSet(config.String()) != nil {
		e.logger.Error("could not update the resolved AmneziaWG peer")
	}
	if err := e.device.BindUpdate(); err != nil {
		e.logger.Error("could not reopen AmneziaWG transport: ", err)
	}
}

func (e *awgEndpoint) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	if !e.ready.Load() {
		return nil, errors.New("AmneziaWG is not ready")
	}
	if destination.IsDomain() {
		addresses, err := e.dns.Lookup(ctx, destination.Fqdn, adapter.DNSQueryOptions{})
		if err != nil {
			return nil, err
		}
		return N.DialSerial(ctx, e.stack, network, destination, addresses)
	}
	return e.stack.DialContext(ctx, network, destination)
}

func (e *awgEndpoint) ListenPacketWithDestination(ctx context.Context, destination M.Socksaddr) (net.PacketConn, netip.Addr, error) {
	if !e.ready.Load() {
		return nil, netip.Addr{}, errors.New("AmneziaWG is not ready")
	}
	address := destination.Addr
	var packet net.PacketConn
	var err error
	if destination.IsDomain() {
		addresses, lookupErr := e.dns.Lookup(ctx, destination.Fqdn, adapter.DNSQueryOptions{})
		if lookupErr != nil {
			return nil, netip.Addr{}, lookupErr
		}
		packet, address, err = N.ListenSerial(ctx, e.stack, destination, addresses)
	} else {
		packet, err = e.stack.ListenPacket(ctx, destination)
	}
	if err != nil {
		return nil, netip.Addr{}, err
	}
	return iponly.NewPacketConn(e.logger, packet), address, nil
}

func (e *awgEndpoint) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	packet, address, err := e.ListenPacketWithDestination(ctx, destination)
	if err != nil {
		return nil, err
	}
	if destination.IsDomain() && address.IsValid() {
		return bufio.NewNATPacketConn(bufio.NewPacketConn(packet), M.SocksaddrFrom(address, destination.Port), destination), nil
	}
	return packet, nil
}
