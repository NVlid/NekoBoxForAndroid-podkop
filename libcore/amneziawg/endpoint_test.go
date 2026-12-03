//go:build with_gvisor

package amneziawg

import (
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"net"
	"net/netip"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
)

func TestAmneziaWGDatagramsAndRebind(t *testing.T) {
	firstKey, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	secondKey, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	headerKey := make([]byte, 32)
	if _, err := rand.Read(headerKey); err != nil {
		t.Fatal(err)
	}
	parameters := map[string]string{
		"s1": "16", "s2": "16", "s3": "16", "s4": "16",
		"header_protection_key": base64.StdEncoding.EncodeToString(headerKey),
	}
	startPeer := func(local string, key *ecdh.PrivateKey, remote string, remoteKey *ecdh.PublicKey, port uint16) *awgEndpoint {
		t.Helper()
		created, err := newEndpoint(t.Context(), nil, log.NewNOPFactory().Logger(), local, Options{
			Address: []netip.Prefix{netip.MustParsePrefix(local + "/32")}, Parameters: parameters,
			PrivateKey: base64.StdEncoding.EncodeToString(key.Bytes()),
			Peers: []option.WireGuardPeer{{
				Address: "127.0.0.1", Port: port, PublicKey: base64.StdEncoding.EncodeToString(remoteKey.Bytes()),
				AllowedIPs: []netip.Prefix{netip.MustParsePrefix(remote + "/32")},
			}},
		})
		if err != nil {
			t.Fatal(err)
		}
		ep := created.(*awgEndpoint)
		if err := ep.start(); err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = ep.close() })
		return ep
	}
	server := startPeer("10.23.0.1", firstKey, "10.23.0.2", secondKey.PublicKey(), 1)
	status, err := server.device.IpcGet()
	if err != nil {
		t.Fatal(err)
	}
	_, portField, found := strings.Cut(status, "listen_port=")
	port, err := strconv.ParseUint(strings.SplitN(portField, "\n", 2)[0], 10, 16)
	if !found || err != nil || port == 0 {
		t.Fatal("server has no UDP port")
	}
	client := startPeer("10.23.0.2", secondKey, "10.23.0.1", firstKey.PublicKey(), uint16(port))
	serverSocket, err := server.ListenPacket(t.Context(), M.ParseSocksaddr("10.23.0.2:1"))
	if err != nil {
		t.Fatal(err)
	}
	defer serverSocket.Close()
	destination := M.SocksaddrFromNet(serverSocket.LocalAddr())

	for _, payload := range []string{"before rebind", "after rebind"} {
		socket, err := client.ListenPacket(t.Context(), destination)
		if err != nil {
			t.Fatal(err)
		}
		defer socket.Close()
		deadline := time.Now().Add(5 * time.Second)
		_ = serverSocket.SetDeadline(deadline)
		_ = socket.SetDeadline(deadline)
		if _, err := socket.WriteTo([]byte(payload), net.UDPAddrFromAddrPort(destination.AddrPort())); err != nil {
			t.Fatal(err)
		}
		var buffer [64]byte
		n, from, err := serverSocket.ReadFrom(buffer[:])
		if err != nil || string(buffer[:n]) != payload {
			t.Fatalf("server read %q: %v", buffer[:n], err)
		}
		if _, err := serverSocket.WriteTo(buffer[:n], from); err != nil {
			t.Fatal(err)
		}
		n, _, err = socket.ReadFrom(buffer[:])
		if err != nil || string(buffer[:n]) != payload {
			t.Fatalf("client read %q: %v", buffer[:n], err)
		}
		client.updateBind(t.Context())
	}
}
