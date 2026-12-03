//go:build with_gvisor

package amneziawg

import (
	"context"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"io"
	"net"
	"net/netip"
	"runtime"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	awgtun "github.com/amnezia-vpn/amneziawg-go/v3/tun"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-box/transport/wireguard"
	"github.com/sagernet/sing-tun"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

type echoHandler struct{}

func (echoHandler) JudgeFlow(uint8, netip.AddrPort, netip.AddrPort, []byte) tun.FlowVerdict {
	return tun.FlowVerdict{Action: tun.ActionAccept}
}

func (echoHandler) NewConnectionEx(_ context.Context, connection net.Conn, _, _ M.Socksaddr, _ N.CloseHandlerFunc) {
	defer connection.Close()
	_, _ = io.Copy(connection, connection)
}

func (echoHandler) NewPacketConnectionEx(_ context.Context, connection N.PacketConn, _, _ M.Socksaddr, _ N.CloseHandlerFunc) {
	_ = connection.Close()
}

func (echoHandler) NewDNSPacket([]byte, M.Socksaddr, M.Socksaddr, N.PacketWriter) {}

func TestAmneziaWGAgainstUpstreamDevice(t *testing.T) {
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
	options := func(local string, key *ecdh.PrivateKey, remote string, remoteKey *ecdh.PublicKey, port uint16) Options {
		return Options{
			Address: []netip.Prefix{netip.MustParsePrefix(local + "/32")}, Parameters: parameters,
			PrivateKey: base64.StdEncoding.EncodeToString(key.Bytes()),
			Peers: []option.WireGuardPeer{{
				Address: "127.0.0.1", Port: port, PublicKey: base64.StdEncoding.EncodeToString(remoteKey.Bytes()),
				AllowedIPs: []netip.Prefix{netip.MustParsePrefix(remote + "/32")},
			}},
		}
	}
	serverOptions := options("10.23.0.1", firstKey, "10.23.0.2", secondKey.PublicKey(), 1)
	stack, err := wireguard.NewDevice(wireguard.DeviceOptions{
		Context: t.Context(), MTU: 1280, Address: serverOptions.Address, Handler: echoHandler{},
		Logger: log.NewNOPFactory().Logger(), UDPTimeout: time.Minute, ICMPTimeout: time.Second,
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := stack.Start(); err != nil {
		_ = stack.Close()
		t.Fatal(err)
	}
	serverBind := conn.NewStdNetBind()
	if runtime.GOOS == "windows" {
		// The upstream standard bind uses WSARecvMsg ancillary buffers, whose
		// Linux-shaped implementation is not used by the upstream Windows client.
		serverBind = &protectedBind{ctx: t.Context(), dialer: N.SystemDialer}
	}
	server := device.NewDevice(
		&stackDevice{Device: stack, events: make(chan awgtun.Event)},
		serverBind,
		device.NewLogger(device.LogLevelSilent, ""),
	)
	t.Cleanup(server.Close)
	config, err := deviceConfig(serverOptions)
	if err != nil {
		t.Fatal(err)
	}
	peer, err := newPeerConfig(serverOptions.Peers[0])
	if err != nil {
		t.Fatal(err)
	}
	if err := server.IpcSet(config + peer.ipc); err != nil {
		t.Fatal(err)
	}
	if err := server.Up(); err != nil {
		t.Fatal(err)
	}
	status, err := server.IpcGet()
	if err != nil {
		t.Fatal(err)
	}
	_, portField, found := strings.Cut(status, "listen_port=")
	port, err := strconv.ParseUint(strings.SplitN(portField, "\n", 2)[0], 10, 16)
	if !found || err != nil || port == 0 {
		t.Fatal("server has no UDP port")
	}
	created, err := newEndpoint(t.Context(), nil, log.NewNOPFactory().Logger(), "test",
		options("10.23.0.2", secondKey, "10.23.0.1", firstKey.PublicKey(), uint16(port)))
	if err != nil {
		t.Fatal(err)
	}
	client := created.(*awgEndpoint)
	if err := client.start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = client.close() })
	serverSocket, err := stack.ListenPacket(t.Context(), M.ParseSocksaddr("10.23.0.2:1"))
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

	ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
	defer cancel()
	tcp, err := client.DialContext(ctx, N.NetworkTCP, M.ParseSocksaddr("10.23.0.1:8080"))
	if err != nil {
		t.Fatal(err)
	}
	defer tcp.Close()
	_ = tcp.SetDeadline(time.Now().Add(5 * time.Second))
	payload := []byte("TCP through AmneziaWG")
	if _, err := tcp.Write(payload); err != nil {
		t.Fatal(err)
	}
	reply := make([]byte, len(payload))
	if _, err := io.ReadFull(tcp, reply); err != nil || string(reply) != string(payload) {
		t.Fatalf("TCP echo %q: %v", reply, err)
	}
}
