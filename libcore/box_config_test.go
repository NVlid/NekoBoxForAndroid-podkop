package libcore

import (
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"fmt"
	"strings"
	"testing"
)

func TestXHTTPProfileWithoutPaddingOptions(t *testing.T) {
	for _, profile := range []struct {
		name      string
		transport string
	}{
		{"default", `{"type":"xhttp","path":"/xhttp"}`},
		{"separate download", `{"type":"xhttp","path":"/xhttp","mode":"packet-up","download":{"server":"127.0.0.1","server_port":80,"path":"/down"}}`},
	} {
		t.Run(profile.name, func(t *testing.T) {
			config := fmt.Sprintf(`{"outbounds":[{"type":"vless","tag":"proxy","server":"127.0.0.1","server_port":80,"uuid":"00000000-0000-4000-8000-000000000001","transport":%s}]}`, profile.transport)
			instance, err := NewSingBoxInstanceForTest(config, nil)
			if err != nil {
				t.Fatal(err)
			}
			t.Cleanup(func() {
				if err := instance.Close(); err != nil {
					t.Error(err)
				}
			})
		})
	}
}

func TestWireGuardProfileWithReserved(t *testing.T) {
	client, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	server, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	const config = `{
		"endpoints":[{"type":"wireguard","tag":"proxy","address":["10.44.0.2/32"],
		"private_key":%q,"peers":[{"address":"127.0.0.1","port":51820,"public_key":%q,
		"allowed_ips":["10.44.0.1/32"],"reserved":%s}]}],"route":{"final":"proxy"}
	}`
	for _, spec := range []struct {
		reserved string
		valid    bool
	}{
		{`[]`, true},
		{`[4,5,6]`, true},
		{`[4,5]`, false},
	} {
		t.Run(spec.reserved, func(t *testing.T) {
			json := fmt.Sprintf(config, base64.StdEncoding.EncodeToString(client.Bytes()),
				base64.StdEncoding.EncodeToString(server.PublicKey().Bytes()), spec.reserved)
			instance, err := NewSingBoxInstanceForTest(json, nil)
			if instance != nil {
				t.Cleanup(func() { _ = instance.Close() })
			}
			if !spec.valid {
				if err == nil || !strings.Contains(err.Error(), "reserved must have three bytes") {
					t.Fatalf("expected invalid reserved length; got %v", err)
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
		})
	}
}
