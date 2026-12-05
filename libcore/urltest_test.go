package libcore

import (
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
)

func TestUrlTestNeedsOnlyOneResponse(t *testing.T) {
	var requests atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if requests.Add(1) != 1 {
			w.WriteHeader(http.StatusServiceUnavailable)
			return
		}
		http.Redirect(w, r, "/should-not-be-requested", http.StatusFound)
	}))
	defer server.Close()

	latency, err := UrlTest(nil, server.URL, 1000)
	if err != nil || latency < 1 || requests.Load() != 1 {
		t.Fatalf("UrlTest = %d ms, %v; requests = %d", latency, err, requests.Load())
	}
}

func TestUrlTestPrefersProxyOverDefaultRoute(t *testing.T) {
	var directRequests atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		directRequests.Add(1)
		w.WriteHeader(http.StatusNoContent)
	}))
	defer server.Close()

	instance, err := NewSingBoxInstanceForTest(`{
		"log": {"disabled": true},
		"outbounds": [
			{"type": "direct", "tag": "direct"},
			{"type": "socks", "tag": "proxy", "server": "127.0.0.1", "server_port": 1}
		],
		"route": {"final": "direct"}
	}`, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer instance.Close()

	if _, err := UrlTest(instance, server.URL, 1000); err == nil || directRequests.Load() != 0 {
		t.Fatalf("UrlTest = %v; direct requests = %d", err, directRequests.Load())
	}
}
