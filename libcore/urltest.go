package libcore

import (
	"context"
	"crypto/tls"
	"fmt"
	"libcore/device"
	"net"
	"net/http"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/common/ntp"
)

func UrlTest(instance *BoxInstance, link string, timeout int32) (latency int32, err error) {
	defer device.DeferPanicToError("box.UrlTest", func(recovered error) { err = recovered })
	if instance == nil {
		instance = mainInstance.Load()
	}

	parent := context.Background()
	dial := (&net.Dialer{}).DialContext
	if instance != nil {
		parent = instance.ctx
		manager := instance.Outbound()
		outbound, found := manager.Outbound("proxy")
		if !found {
			// A full custom config may use its own outbound tags.
			outbound = manager.Default()
		}
		dial = func(ctx context.Context, network, addr string) (net.Conn, error) {
			return outbound.DialContext(ctx, network, metadata.ParseSocksaddr(addr))
		}
	}

	return measureURLTest(parent, dial, link, time.Duration(timeout)*time.Millisecond)
}

func measureURLTest(parent context.Context, dial func(context.Context, string, string) (net.Conn, error), link string, timeout time.Duration) (int32, error) {
	ctx, cancel := context.WithTimeout(parent, timeout)
	defer cancel()
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, link, nil)
	if err != nil {
		return 0, err
	}
	transport := &http.Transport{
		DialContext: func(_ context.Context, network, addr string) (net.Conn, error) {
			// The transport normally detaches dials from request cancellation.
			return dial(ctx, network, addr)
		},
		TLSClientConfig: &tls.Config{
			RootCAs: adapter.RootPoolFromContext(parent),
			Time:    ntp.TimeFuncFromContext(parent),
		},
		ForceAttemptHTTP2: true,
	}
	defer transport.CloseIdleConnections()
	client := &http.Client{
		Transport: transport,
		CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}

	start := time.Now()
	response, err := client.Do(request)
	elapsed := time.Since(start)
	if err != nil {
		return 0, err
	}
	defer response.Body.Close()
	if response.StatusCode >= http.StatusBadRequest {
		return 0, fmt.Errorf("unexpected HTTP status: %s", response.Status)
	}
	return int32(max(1, elapsed.Milliseconds())), nil
}
