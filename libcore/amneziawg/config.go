package amneziawg

import (
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"net/netip"
	"strconv"
	"strings"

	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
)

type Options struct {
	option.DialerOptions
	Address    []netip.Prefix         `json:"address"`
	PrivateKey string                 `json:"private_key"`
	ListenPort uint16                 `json:"listen_port,omitempty"`
	MTU        uint32                 `json:"mtu,omitempty"`
	Peers      []option.WireGuardPeer `json:"peers"`
	Parameters map[string]string      `json:"parameters,omitempty"`
}

func keyHex(value, name string) (string, error) {
	key, err := base64.StdEncoding.DecodeString(value)
	if err != nil || len(key) != 32 {
		return "", fmt.Errorf("invalid AmneziaWG %s (expected a 32-byte base64 key)", name)
	}
	return hex.EncodeToString(key), nil
}

func deviceConfig(options Options) (string, error) {
	if len(options.Address) == 0 || len(options.Peers) == 0 {
		return "", errors.New("AmneziaWG requires a local address and at least one peer")
	}
	const maxUDPPayload = 65507
	if options.MTU != 0 && (options.MTU < 68 || options.MTU > maxUDPPayload-32) {
		return "", errors.New("invalid AmneziaWG MTU")
	}
	for _, address := range options.Address {
		if address.Addr().Is6() && options.MTU != 0 && options.MTU < 1280 {
			return "", errors.New("AmneziaWG with an IPv6 address requires MTU >= 1280")
		}
	}
	if options.Detour != "" && options.ListenPort != 0 {
		return "", errors.New("AmneziaWG listen_port cannot be combined with detour")
	}
	privateKey, err := keyHex(options.PrivateKey, "private key")
	if err != nil {
		return "", err
	}
	var config strings.Builder
	fmt.Fprintln(&config, "private_key="+privateKey)
	if options.ListenPort != 0 {
		fmt.Fprintln(&config, "listen_port="+strconv.Itoa(int(options.ListenPort)))
	}
	for key, value := range options.Parameters {
		if value == "" || len(value) > 8192 || strings.ContainsAny(value, "\r\n\x00") {
			return "", fmt.Errorf("invalid value for AmneziaWG parameter %q", key)
		}
		switch key {
		case "jc", "jmin", "jmax", "s1", "s2", "s3", "s4":
			// Device IPC accepts uint32 junk settings and uint16 prefixes.
			// Keep them within the documented width and the UDP payload budget.
			number, parseErr := strconv.ParseUint(value, 10, 16)
			limit := uint64(maxUDPPayload)
			switch key {
			case "jc":
				limit = 65535
			case "s1":
				limit -= 148
			case "s2":
				limit -= 92
			case "s3":
				limit -= 64
			case "s4":
				mtu := options.MTU
				if mtu == 0 {
					mtu = 1280
				}
				limit -= uint64(mtu) + 32
			}
			if parseErr != nil || number > limit {
				return "", fmt.Errorf("invalid size or count for AmneziaWG parameter %q", key)
			}
		case "h1", "h2", "h3", "h4",
			"i1", "i2", "i3", "i4", "i5", "content_padding_addition", "rekey_after_time",
			"rekey_timeout", "reject_after_time", "keepalive_timeout", "max_handshake_attempts":
		case "header_protection_key":
			value, err = keyHex(value, "header protection key")
			if err != nil {
				return "", err
			}
		case "random_trailers", "disable_cookies":
			switch value {
			case "on":
				value = "true"
			case "off":
				value = "false"
			}
		default:
			return "", fmt.Errorf("unsupported AmneziaWG parameter %q", key)
		}
		fmt.Fprintf(&config, "%s=%s\n", key, value)
	}
	return config.String(), nil
}

type peerConfig struct {
	key      string
	endpoint M.Socksaddr
	ipc      string
}

func newPeerConfig(peer option.WireGuardPeer) (peerConfig, error) {
	key, err := keyHex(peer.PublicKey, "peer public key")
	if err != nil {
		return peerConfig{}, err
	}
	destination := M.ParseSocksaddrHostPort(peer.Address, peer.Port)
	if !destination.IsValid() || peer.Port == 0 || len(peer.AllowedIPs) == 0 {
		return peerConfig{}, errors.New("AmneziaWG peer requires an endpoint and AllowedIPs")
	}
	var config strings.Builder
	fmt.Fprintln(&config, "public_key="+key)
	if peer.PreSharedKey != "" {
		value, err := keyHex(peer.PreSharedKey, "preshared key")
		if err != nil {
			return peerConfig{}, err
		}
		fmt.Fprintln(&config, "preshared_key="+value)
	}
	for _, prefix := range peer.AllowedIPs {
		fmt.Fprintln(&config, "allowed_ip="+prefix.Masked().String())
	}
	if peer.PersistentKeepaliveInterval != 0 {
		fmt.Fprintln(&config, "persistent_keepalive_interval="+strconv.Itoa(int(peer.PersistentKeepaliveInterval)))
	}
	return peerConfig{key: key, endpoint: destination, ipc: config.String()}, nil
}
