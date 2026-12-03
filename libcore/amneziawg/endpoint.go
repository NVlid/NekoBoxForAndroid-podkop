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
	ctx        context.Context
	logger     log.ContextLogger
	dns        adapter.DNSRouter
	dialer     N.Dialer
	options    Options
	config     string
	peers      []peerConfig
	peerDNS    adapter.DNSQueryOptions
	hasIPPeer  bool
	hasDNSPeer bool
	stack      wireguard.Device
	device     *device.Device
	mu         sync.Mutex
	ready      atomic.Bool

	lookupMu       sync.Mutex
	resolvedPeers  map[string]netip.AddrPort
	nextPeerLookup time.Time
	peerLookupErr  error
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
		ep.hasIPPeer = ep.hasIPPeer || parsed.endpoint.IsIP()
		ep.hasDNSPeer = ep.hasDNSPeer || parsed.endpoint.IsDomain()
		ep.peers = append(ep.peers, parsed)
	}
	ep.dialer, err = dialer.New(ctx, options.DialerOptions, false)
	if err != nil {
		return nil, err
	}
	if ep.hasDNSPeer {
		ep.peerDNS, err = dialer.NewDNSQueryOptions(ctx, options.DomainResolver, false)
		if err != nil {
			return nil, err
		}
		ep.resolvedPeers = make(map[string]netip.AddrPort)
	}
	return ep, nil
}

func (e *awgEndpoint) Start(stage adapter.StartStage, scope *adapter.Scope) error {
	switch stage {
	case adapter.StartStateInitialize:
		scope.Add(e.close)
	case adapter.StartStateStart:
		return e.start()
	}
	return nil
}

func (e *awgEndpoint) start() error {
	var config strings.Builder
	config.WriteString(e.config)
	for _, peer := range e.peers {
		config.WriteString(peer.ipc)
		if peer.endpoint.IsIP() {
			fmt.Fprintln(&config, "endpoint="+peer.endpoint.AddrPort().String())
		}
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
	if ctx.Err() != nil {
		return
	}
	e.lookupMu.Lock()
	e.nextPeerLookup = time.Time{}
	e.lookupMu.Unlock()
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.device != nil {
		if err := e.device.BindUpdate(); err != nil {
			e.logger.Error("could not reopen AmneziaWG transport: ", err)
		}
	}
}

func (e *awgEndpoint) prepare(ctx context.Context) error {
	if !e.ready.Load() {
		return errors.New("AmneziaWG is not ready")
	}
	if !e.hasDNSPeer {
		return nil
	}

	// Resolve server names on demand. A stale or unreachable profile in a
	// selector must not prevent the VPN service from starting.
	e.lookupMu.Lock()
	defer e.lookupMu.Unlock()
	if time.Now().Before(e.nextPeerLookup) {
		return e.peerLookupErr
	}
	ctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	var config strings.Builder
	updates := make(map[string]netip.AddrPort)
	var lookupErr error
	for _, peer := range e.peers {
		if !peer.endpoint.IsDomain() {
			continue
		}
		addresses, err := e.dns.Lookup(ctx, peer.endpoint.Fqdn, e.peerDNS)
		if err != nil || len(addresses) == 0 {
			lookupErr = errors.New("could not resolve an AmneziaWG peer")
			continue
		}
		address := netip.AddrPortFrom(addresses[0].Unmap(), peer.endpoint.Port)
		if address != e.resolvedPeers[peer.key] {
			fmt.Fprintf(&config, "public_key=%s\nupdate_only=true\nendpoint=%s\n", peer.key, address)
			updates[peer.key] = address
		}
	}
	if err := ctx.Err(); err != nil {
		return err
	}
	if config.Len() != 0 {
		e.mu.Lock()
		if e.device == nil {
			e.mu.Unlock()
			return net.ErrClosed
		}
		err := e.device.IpcSet(config.String())
		e.mu.Unlock()
		if err != nil {
			return errors.New("could not update AmneziaWG peers")
		}
		for key, address := range updates {
			e.resolvedPeers[key] = address
		}
	}
	e.peerLookupErr = nil
	e.nextPeerLookup = time.Now().Add(30 * time.Second)
	if lookupErr != nil {
		e.nextPeerLookup = time.Now().Add(time.Second)
		if !e.hasIPPeer && len(e.resolvedPeers) == 0 {
			e.peerLookupErr = lookupErr
		}
	}
	return e.peerLookupErr
}

func (e *awgEndpoint) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	if err := e.prepare(ctx); err != nil {
		return nil, err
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
	if err := e.prepare(ctx); err != nil {
		return nil, netip.Addr{}, err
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
