package libcore

import (
	"context"
	"crypto/tls"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestAllowInsecureIsRequestScoped(t *testing.T) {
	for _, mode := range []struct {
		name      string
		keepAlive bool
	}{
		{name: "HTTP/1.1"},
		{name: "HTTP/2", keepAlive: true},
	} {
		t.Run(mode.name, func(t *testing.T) {
			server := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
				io.WriteString(w, "ok")
			}))
			server.EnableHTTP2 = mode.keepAlive
			server.StartTLS()
			defer server.Close()

			client := NewHttpClient()
			defer client.Close()
			if mode.keepAlive {
				client.KeepAlive()
			}

			for _, allowInsecure := range []bool{false, true, false} {
				request := client.NewRequest()
				if err := request.SetURL(server.URL); err != nil {
					t.Fatal(err)
				}
				if allowInsecure {
					request.AllowInsecure()
				}
				response, err := request.Execute()
				if !allowInsecure {
					var verifyError *tls.CertificateVerificationError
					if !errors.As(err, &verifyError) {
						t.Fatalf("expected certificate verification error, got %v", err)
					}
					continue
				}
				if err != nil {
					t.Fatal(err)
				}
				if content, err := response.GetContent(); err != nil || string(content) != "ok" {
					t.Fatalf("unexpected response %q: %v", content, err)
				}
			}
		})
	}
}

func TestDirectRequestCancellation(t *testing.T) {
	serverStarted := make(chan struct{})
	serverCanceled := make(chan struct{})
	server := httptest.NewServer(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		close(serverStarted)
		<-r.Context().Done()
		close(serverCanceled)
	}))
	defer server.Close()

	client := newHTTPClient()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	client.ctx = ctx
	defer client.Close()
	client.TryH3Direct()
	request := client.NewRequest()
	if err := request.SetURL(server.URL); err != nil {
		t.Fatal(err)
	}
	result := make(chan error, 1)
	go func() {
		_, err := request.Execute()
		result <- err
	}()
	select {
	case <-serverStarted:
	case <-time.After(5 * time.Second):
		t.Fatal("request did not reach the server")
	}
	cancel()
	select {
	case err := <-result:
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("want context cancellation, got %v", err)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("request did not return after cancellation")
	}
	select {
	case <-serverCanceled:
	case <-time.After(5 * time.Second):
		t.Fatal("cancellation did not reach the server")
	}
}

func TestResponseSizeLimit(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		io.WriteString(w, strings.Repeat("x", 32))
	}))
	defer server.Close()

	client := NewHttpClient()
	defer client.Close()
	request := client.NewRequest()
	if err := request.SetURL(server.URL); err != nil {
		t.Fatal(err)
	}
	response, err := request.Execute()
	if err != nil {
		t.Fatal(err)
	}
	if content, err := response.GetContentLimited(16); content != nil || err == nil {
		t.Fatalf("oversized response accepted: %q, %v", content, err)
	}
	if _, err := response.GetContent(); err == nil {
		t.Fatal("truncated response returned from cache as valid content")
	}
}
