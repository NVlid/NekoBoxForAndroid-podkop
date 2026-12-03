package libcore

import (
	"bytes"
	"context"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"libcore/device"
	"libcore/ech"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"strconv"
	"sync"
	"time"

	"github.com/sagernet/quic-go"
	"github.com/sagernet/quic-go/http3"
	"github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/protocol/socks"
	"github.com/sagernet/sing/protocol/socks/socks5"
)

var errFailConnectSocks5 = errors.New("fail connect socks5")

const (
	httpTimeout    = 60 * time.Second
	connectTimeout = 5 * time.Second
	headerTimeout  = 15 * time.Second
)

type HTTPClient interface {
	RestrictedTLS()
	ModernTLS()
	PinnedTLS12()
	PinnedSHA256(sumHex string)
	TrySocks5(port int32)
	TryH3Direct()
	KeepAlive()
	NewRequest() HTTPRequest
	Close()
}

type HTTPRequest interface {
	SetURL(link string) error
	SetMethod(method string)
	SetHeader(key string, value string)
	SetContent(content []byte)
	SetContentString(content string)
	SetUserAgent(userAgent string)
	AllowInsecure()
	Execute() (HTTPResponse, error)
}

type HTTPResponse interface {
	GetHeader(string) *StringBox
	GetContent() ([]byte, error)
	GetContentLimited(max int32) ([]byte, error)
	GetContentString() (*StringBox, error)
	WriteTo(path string) error
}

var (
	_ HTTPClient   = (*httpClient)(nil)
	_ HTTPRequest  = (*httpRequest)(nil)
	_ HTTPResponse = (*httpResponse)(nil)
)

type httpClient struct {
	tls           tls.Config
	h1h2Transport http.Transport
	h1h2Client    http.Client
	trySocks5     bool
	tryH3Direct   bool
	ctx           context.Context
}

func NewHttpClient() HTTPClient {
	return newHTTPClient()
}

func newHTTPClient() *httpClient {
	client := new(httpClient)
	client.h1h2Client.Transport = &client.h1h2Transport
	client.h1h2Client.Timeout = httpTimeout
	client.h1h2Transport.DialContext = (&net.Dialer{Timeout: connectTimeout}).DialContext
	client.h1h2Transport.TLSClientConfig = &client.tls
	client.h1h2Transport.TLSHandshakeTimeout = headerTimeout
	client.h1h2Transport.ResponseHeaderTimeout = headerTimeout
	client.h1h2Transport.DisableKeepAlives = true
	return client
}

func (c *httpClient) ModernTLS() {
	c.tls.MinVersion = tls.VersionTLS12
	// c.tls.CipherSuites = nekoutils.Map(tls.CipherSuites(), func(it *tls.CipherSuite) uint16 { return it.ID })
}

func (c *httpClient) RestrictedTLS() {
	c.tls.MinVersion = tls.VersionTLS13
	// c.tls.CipherSuites = nekoutils.Map(nekoutils.Filter(tls.CipherSuites(), func(it *tls.CipherSuite) bool {
	// 	return nekoutils.Contains(it.SupportedVersions, uint16(tls.VersionTLS13))
	// }), func(it *tls.CipherSuite) uint16 {
	// 	return it.ID
	// })
}

func (c *httpClient) PinnedTLS12() {
	c.tls.MinVersion = tls.VersionTLS12
	c.tls.MaxVersion = tls.VersionTLS12
}

func (c *httpClient) PinnedSHA256(sumHex string) {
	c.tls.VerifyPeerCertificate = func(rawCerts [][]byte, verifiedChains [][]*x509.Certificate) error {
		for _, rawCert := range rawCerts {
			certSum := sha256.Sum256(rawCert)
			if sumHex == hex.EncodeToString(certSum[:]) {
				return nil
			}
		}
		return errors.New("pinned sha256 sum mismatch")
	}
}

func (c *httpClient) TrySocks5(port int32) {
	dialer := &net.Dialer{Timeout: connectTimeout}
	c.h1h2Transport.DialContext = func(ctx context.Context, network, addr string) (net.Conn, error) {
		conn, err := dialer.DialContext(ctx, "tcp", "127.0.0.1:"+strconv.Itoa(int(port)))
		if err == nil {
			deadline := time.Now().Add(connectTimeout)
			if limit, ok := ctx.Deadline(); ok && limit.Before(deadline) {
				deadline = limit
			}
			_ = conn.SetDeadline(deadline)
			stop := context.AfterFunc(ctx, func() { conn.Close() })
			_, err = socks.ClientHandshake5(conn, socks5.CommandConnect, metadata.ParseSocksaddr(addr), "", "")
			if stop() && err == nil {
				_ = conn.SetDeadline(time.Time{})
				return conn, nil
			}
			conn.Close()
		}
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		if c.tryH3Direct {
			return nil, fmt.Errorf("%w: %v", errFailConnectSocks5, err)
		}
		return dialer.DialContext(ctx, network, addr)
	}
	c.trySocks5 = true
}

func (c *httpClient) TryH3Direct() {
	c.tryH3Direct = true
}

func (c *httpClient) KeepAlive() {
	c.h1h2Transport.ForceAttemptHTTP2 = true
	c.h1h2Transport.DisableKeepAlives = false
}

func (c *httpClient) NewRequest() HTTPRequest {
	req := &httpRequest{httpClient: c}
	req.request = http.Request{
		Method: "GET",
		Header: http.Header{},
	}
	if c.ctx != nil {
		req.request = *req.request.WithContext(c.ctx)
	}
	return req
}

func (c *httpClient) Close() {
	c.h1h2Transport.CloseIdleConnections()
}

type httpRequest struct {
	*httpClient
	request       http.Request
	allowInsecure bool
}

func (r *httpRequest) AllowInsecure() {
	r.allowInsecure = true
}

func (r *httpRequest) SetURL(link string) (err error) {
	r.request.URL, err = url.Parse(link)
	if err != nil {
		return
	}
	if r.request.URL.User != nil {
		user := r.request.URL.User.Username()
		password, _ := r.request.URL.User.Password()
		r.request.SetBasicAuth(user, password)
	}
	return
}

func (r *httpRequest) SetMethod(method string) {
	r.request.Method = method
}

func (r *httpRequest) SetHeader(key string, value string) {
	r.request.Header.Set(key, value)
}

func (r *httpRequest) SetUserAgent(userAgent string) {
	r.request.Header.Set("User-Agent", userAgent)
}

func (r *httpRequest) SetContent(content []byte) {
	buffer := bytes.Buffer{}
	buffer.Write(content)
	r.request.Body = io.NopCloser(bytes.NewReader(buffer.Bytes()))
	r.request.ContentLength = int64(len(content))
}

func (r *httpRequest) SetContentString(content string) {
	r.SetContent([]byte(content))
}

func (r *httpRequest) Execute() (response HTTPResponse, err error) {
	defer device.DeferPanicToError("http execute", func(recovered error) {
		log.Println(recovered)
		err = recovered
	})
	ctx, cancel := context.WithTimeout(r.request.Context(), httpTimeout)
	defer func() {
		if response == nil {
			cancel()
		}
	}()
	rawResponse, err := r.execute(r.request.WithContext(ctx))
	if err != nil {
		return nil, err
	}
	rawResponse.Body = &cancelOnClose{ReadCloser: rawResponse.Body, cancel: cancel}
	return checkHTTPResponse(rawResponse)
}

func (r *httpRequest) execute(request *http.Request) (*http.Response, error) {
	// full direct
	if r.tryH3Direct && !r.trySocks5 {
		return r.doH3Direct(request)
	}
	client := &r.h1h2Client
	if r.allowInsecure {
		// Isolate both the TLS configuration and the pool of authenticated connections.
		transport := r.h1h2Transport.Clone()
		transport.TLSClientConfig.InsecureSkipVerify = true
		defer transport.CloseIdleConnections()
		separateClient := *client
		separateClient.Transport = transport
		client = &separateClient
	}
	response, err := client.Do(request)
	if err != nil {
		// trySocks5 && tryH3Direct
		if r.tryH3Direct && errors.Is(err, errFailConnectSocks5) {
			return r.doH3Direct(request)
		}
		return nil, err
	}
	return response, nil
}

func checkHTTPResponse(response *http.Response) (HTTPResponse, error) {
	httpResp := &httpResponse{Response: response}
	if response.StatusCode != http.StatusOK {
		defer response.Body.Close()
		return nil, errors.New(httpResp.errorString())
	}
	return httpResp, nil
}

func (r *httpRequest) doH3Direct(request *http.Request) (*http.Response, error) {
	tlsConfig := r.tls.Clone()
	tlsConfig.InsecureSkipVerify = r.allowInsecure
	dialer := &net.Dialer{Timeout: connectTimeout}
	tcpClient := &http.Client{
		Timeout: httpTimeout,
		Transport: &http.Transport{
			DialContext: dialer.DialContext,
			DialTLSContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
				ctx, cancel := context.WithTimeout(ctx, headerTimeout)
				defer cancel()
				conn, err := dialer.DialContext(ctx, network, addr)
				if err != nil {
					return nil, err
				}
				domain, _, _ := net.SplitHostPort(addr)
				var tlsConn *tls.Conn
				if gLocalDNSTransport != nil {
					echTLS := ech.NewECHClientConfig(domain, tlsConfig, gLocalDNSTransport)
					tlsConn, err = echTLS.Client(ctx, conn)
				} else {
					config := tlsConfig.Clone()
					config.ServerName = domain
					tlsConn = tls.Client(conn, config)
				}
				if err == nil {
					err = tlsConn.HandshakeContext(ctx)
				}
				if err != nil {
					conn.Close()
					return nil, err
				}
				return tlsConn, nil
			},
			DisableKeepAlives:     true,
			ResponseHeaderTimeout: headerTimeout,
		},
	}
	response, err := tcpClient.Do(request)
	if err == nil {
		return response, nil
	}
	// Only retry side-effect-free requests that have no body to replay.
	if request.URL.Scheme != "https" || request.Method != http.MethodGet ||
		request.Body != nil || request.Context().Err() != nil {
		return nil, err
	}
	h3Transport := &http3.Transport{
		TLSClientConfig: tlsConfig.Clone(),
		QUICConfig:      &quic.Config{HandshakeIdleTimeout: connectTimeout, MaxIdleTimeout: headerTimeout},
	}
	h3Client := &http.Client{Transport: h3Transport, Timeout: httpTimeout}
	response, h3Err := h3Client.Do(request)
	if h3Err != nil {
		h3Transport.Close()
		return nil, errors.Join(err, h3Err)
	}
	response.Body = &http3ResponseBody{ReadCloser: response.Body, transport: h3Transport}
	return response, nil
}

type cancelOnClose struct {
	io.ReadCloser
	cancel context.CancelFunc
}

func (b *cancelOnClose) Close() error {
	defer b.cancel()
	return b.ReadCloser.Close()
}

type http3ResponseBody struct {
	io.ReadCloser
	transport *http3.Transport
}

func (b *http3ResponseBody) Close() error {
	return errors.Join(b.ReadCloser.Close(), b.transport.Close())
}

type httpResponse struct {
	*http.Response

	getContentOnce sync.Once
	content        []byte
	contentError   error
}

func (h *httpResponse) errorString() string {
	body, err := io.ReadAll(io.LimitReader(h.Body, 101))
	if err != nil {
		return fmt.Sprint("HTTP ", h.Status)
	}
	content := string(body)
	if len(content) > 100 {
		content = content[:100] + " ..."
	}
	return fmt.Sprint("HTTP ", h.Status, ": ", content)
}

func (h *httpResponse) GetHeader(key string) *StringBox {
	return wrapString(h.Header.Get(key))
}

func (h *httpResponse) GetContent() ([]byte, error) {
	return h.readContent(0)
}

func (h *httpResponse) GetContentLimited(max int32) ([]byte, error) {
	return h.readContent(int64(max))
}

func (h *httpResponse) readContent(max int64) ([]byte, error) {
	h.getContentOnce.Do(func() {
		defer h.Body.Close()
		var source io.Reader = h.Body
		if max > 0 {
			source = io.LimitReader(source, max+1)
		}
		h.content, h.contentError = io.ReadAll(source)
		if max > 0 && int64(len(h.content)) > max {
			h.content = nil
			h.contentError = fmt.Errorf("HTTP response exceeds %d bytes", max)
		}
	})
	if max > 0 && int64(len(h.content)) > max {
		return nil, fmt.Errorf("HTTP response exceeds %d bytes", max)
	}
	return h.content, h.contentError
}

func (h *httpResponse) GetContentString() (*StringBox, error) {
	content, err := h.getContentString()
	if err != nil {
		return nil, err
	}
	return wrapString(content), nil
}

func (h *httpResponse) getContentString() (string, error) {
	content, err := h.GetContent()
	if err != nil {
		return "", err
	}
	return string(content), nil
}

func (h *httpResponse) WriteTo(path string) error {
	defer h.Body.Close()
	file, err := os.Create(path)
	if err != nil {
		return err
	}
	defer file.Close()
	_, err = io.Copy(file, h.Body)
	return err
}
