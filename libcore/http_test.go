package libcore

import (
	"crypto/tls"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"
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
