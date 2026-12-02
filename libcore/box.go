package libcore

import (
	"context"
	"errors"
	"fmt"
	"io"
	"libcore/device"
	"log"
	"net"
	"net/http"
	"runtime"
	"runtime/debug"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/matsuridayo/libneko/protect_server"
	"github.com/matsuridayo/libneko/speedtest"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/experimental/v2rayapi"
	"github.com/sagernet/sing-box/protocol/group"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/common/dialer"
	"github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/service"
	"github.com/sagernet/sing/service/pause"
)

var mainInstance atomic.Pointer[BoxInstance]

func VersionBox() string {
	version := []string{
		"sing-box: " + constant.Version,
		runtime.Version() + "@" + runtime.GOOS + "/" + runtime.GOARCH,
	}

	var tags string
	debugInfo, loaded := debug.ReadBuildInfo()
	if loaded {
		for _, setting := range debugInfo.Settings {
			switch setting.Key {
			case "-tags":
				tags = setting.Value
			}
		}
	}

	if tags != "" {
		version = append(version, tags)
	}

	return strings.Join(version, "\n")
}

func ResetAllConnections(system bool) {
	if system {
		if instance := mainInstance.Load(); instance != nil {
			instance.resetNetwork(false)
		}
		log.Println("Reset system connections done")
	} else {
		log.Println("TODO: Reset user connections")
	}
}

type BoxInstance struct {
	access sync.Mutex

	*box.Box
	ctx    context.Context
	cancel context.CancelFunc
	state  int

	v2api        *v2rayapi.StatsService
	selector     *group.Selector
	pauseManager pause.Manager
}

func NewSingBoxInstance(config string, localTransport LocalDNSTransport) (*BoxInstance, error) {
	return newSingBoxInstance(config, localTransport, false)
}

// NewSingBoxInstanceForTest creates an isolated URL-test instance without the
// persistent cache file. Tests run concurrently and must not lock the main
// instance's cache.db through bbolt's file lock.
func NewSingBoxInstanceForTest(config string, localTransport LocalDNSTransport) (*BoxInstance, error) {
	return newSingBoxInstance(config, localTransport, true)
}

func newSingBoxInstance(config string, localTransport LocalDNSTransport, forTest bool) (b *BoxInstance, err error) {
	defer device.DeferPanicToError("NewSingBoxInstance", func(err_ error) { err = err_ })

	// create box context
	ctx, cancel := context.WithCancel(context.Background())
	ctx = box.Context(ctx,
		nekoboxAndroidInboundRegistry(), nekoboxAndroidOutboundRegistry(), nekoboxAndroidEndpointRegistry(),
		nekoboxAndroidDNSTransportRegistry(localTransport), nekoboxAndroidServiceRegistry(),
		nekoboxAndroidCertificateProviderRegistry(),
	)
	ctx = service.ContextWithDefaultRegistry(ctx)
	service.MustRegister[adapter.PlatformInterface](ctx, boxPlatformInterfaceInstance)

	// parse options
	var options option.Options
	err = options.UnmarshalJSONContext(ctx, []byte(config))
	if err != nil {
		cancel()
		return nil, fmt.Errorf("decode config: %v", err)
	}

	// create box
	boxOptions := box.Options{
		Options: options,
		Context: ctx,
	}
	if forTest {
		// A platform log writer makes sing-box create cache.db even when the
		// configuration has no experimental.cache_file block.
		if options.Experimental != nil {
			options.Experimental.CacheFile = nil
		}
		boxOptions.Options = options
	} else {
		boxOptions.PlatformLogWriter = boxPlatformLogWriter
	}
	instance, err := box.New(boxOptions)
	if err != nil {
		cancel()
		return nil, fmt.Errorf("create service: %v", err)
	}

	b = &BoxInstance{
		Box:          instance,
		ctx:          ctx,
		cancel:       cancel,
		pauseManager: service.FromContext[pause.Manager](ctx),
	}

	// selector
	if proxy, ok := b.Outbound().Outbound("proxy"); ok {
		if selector, ok := proxy.(*group.Selector); ok {
			b.selector = selector
		}
	}

	return b, nil
}

func (b *BoxInstance) Start() (err error) {
	b.access.Lock()
	defer b.access.Unlock()

	defer device.DeferPanicToError("box.Start", func(err_ error) { err = err_ })

	if b.state == 0 {
		if err := b.Box.Start(); err != nil {
			return err
		}
		b.state = 1
		return nil
	}
	return errors.New("already started")
}

// ResetNetwork discards connections and DNS results from the previous upstream network.
func (b *BoxInstance) ResetNetwork() {
	b.resetNetwork(true)
}

func (b *BoxInstance) resetNetwork(clearDNS bool) {
	b.access.Lock()
	defer b.access.Unlock()

	if b.state != 1 {
		return
	}
	b.Box.Network().ResetNetwork(b.ctx)
	if clearDNS {
		service.FromContext[adapter.DNSRouter](b.ctx).ClearCache()
	}
}

func (b *BoxInstance) Close() (err error) {
	b.access.Lock()
	defer b.access.Unlock()

	defer device.DeferPanicToError("box.Close", func(err_ error) { err = err_ })

	// no double close
	if b.state == 2 {
		return nil
	}
	b.state = 2

	// clear main instance
	if mainInstance.CompareAndSwap(b, nil) {
		goServeProtect(false)
	}

	// close box
	if b.cancel != nil {
		b.cancel()
	}
	if b.Box != nil {
		b.Box.Close()
	}

	return nil
}

func (b *BoxInstance) Sleep() {
	if b.pauseManager != nil {
		b.pauseManager.DevicePause()
	}
}

func (b *BoxInstance) Wake() {
	if b.pauseManager != nil {
		b.pauseManager.DeviceWake()
	}
}

func (b *BoxInstance) SetAsMain() {
	mainInstance.Store(b)
	goServeProtect(true)
}

func (b *BoxInstance) SetV2rayStats(outbounds string) {
	b.access.Lock()
	defer b.access.Unlock()
	if b.v2api != nil {
		log.Println("duplicate call of SetV2rayStats")
		return
	}
	// sing-box 1.14: the boxapi package is gone; the v2ray stats service of
	// the experimental/v2rayapi package is used directly.
	b.v2api = v2rayapi.NewStatsService(option.V2RayStatsServiceOptions{
		Enabled:   true,
		Outbounds: strings.Split(outbounds, "\n"),
	})
	b.Box.Router().AppendTracker(b.v2api)
}

func (b *BoxInstance) QueryStats(tag, direct string) int64 {
	if b.v2api == nil {
		return 0
	}
	response, err := b.v2api.GetStats(context.TODO(), &v2rayapi.GetStatsRequest{
		Name:   fmt.Sprintf("outbound>>>%s>>>traffic>>>%s", tag, direct),
		Reset_: true,
	})
	if err == nil && response.Stat != nil {
		return response.Stat.Value
	}
	return 0
}

func (b *BoxInstance) SelectOutbound(tag string) bool {
	if b.selector != nil {
		return b.selector.SelectOutbound(tag)
	}
	return false
}

// NewProxyHttpClient dials the active proxy outbound without routing through
// the mixed inbound or falling back to a direct connection.
func (b *BoxInstance) NewProxyHttpClient() HTTPClient {
	client := newHTTPClient()
	client.ctx = b.ctx
	client.h1h2Transport.DialContext = func(ctx context.Context, network, addr string) (net.Conn, error) {
		outbound, _ := b.Outbound().Outbound("proxy")
		for {
			selector, isGroup := outbound.(adapter.OutboundGroup)
			if !isGroup {
				break
			}
			outbound = selector.Selected(network)
		}
		if outbound == nil || outbound.Type() == constant.TypeDirect {
			return nil, errors.New("active proxy outbound is unavailable")
		}
		return outbound.DialContext(ctx, network, metadata.ParseSocksaddr(addr))
	}
	return client
}

func UrlTest(i *BoxInstance, link string, timeout int32) (latency int32, err error) {
	defer device.DeferPanicToError("box.UrlTest", func(err_ error) { err = err_ })
	var connectionTracker adapter.ConnectionTracker
	// test i
	if i != nil {
		if i.v2api != nil {
			connectionTracker = i.v2api
		}
		return speedtest.UrlTest(createProxyHttpClient(i, connectionTracker), link, timeout, speedtest.UrlTestStandard_RTT)
	}
	// test direct
	instance := mainInstance.Load()
	if instance == nil {
		return speedtest.UrlTest(createProxyHttpClient(nil, nil), link, timeout, speedtest.UrlTestStandard_RTT)
	}
	// test mainInstance
	if instance.v2api != nil {
		connectionTracker = instance.v2api
	}
	return speedtest.UrlTest(createProxyHttpClient(instance, connectionTracker), link, timeout, speedtest.UrlTestStandard_RTT)
}

// createProxyHttpClient replaces boxapi.CreateProxyHttpClient of sing-box
// 1.12, removed upstream in 1.13. The requests are dialed through the
// default outbound of the box, as the old boxapi did.
func createProxyHttpClient(b *BoxInstance, _ adapter.ConnectionTracker) *http.Client {
	transport := &http.Transport{
		TLSHandshakeTimeout:   time.Second * 3,
		ResponseHeaderTimeout: time.Second * 3,
	}

	if b != nil {
		transport.DialContext = func(ctx context.Context, network, addr string) (net.Conn, error) {
			defOutboundTag := b.Outbound().Default().Tag()
			conn, err := dialer.NewDetour(b.Outbound(), defOutboundTag, true).DialContext(ctx, network, metadata.ParseSocksaddr(addr))
			if err != nil {
				return nil, err
			}
			return conn, nil
		}
	}

	return &http.Client{
		Transport: transport,
	}
}

var protectCloser io.Closer

func goServeProtect(start bool) {
	if protectCloser != nil {
		protectCloser.Close()
		protectCloser = nil
	}
	if start {
		protectCloser = protect_server.ServeProtect("protect_path", false, 0, func(fd int) {
			intfBox.AutoDetectInterfaceControl(int32(fd))
		})
	}
}
