package libcore

import (
	"errors"
	"fmt"
	"libcore/device"
	"strings"

	"github.com/sagernet/sing-box/adapter"
	C "github.com/sagernet/sing-box/constant"
	M "github.com/sagernet/sing/common/metadata"
)

// MatchRouteConfig prepares an isolated config supplied without listeners,
// then inspects its rules using the same evaluator as the live instance.
func MatchRouteConfig(config string, transport LocalDNSTransport, host string, port int32, network, protocol, inbound, packageName string, uid int32) (result string, err error) {
	b, err := newSingBoxInstance(config, transport, true)
	if err != nil {
		return "", err
	}
	defer b.Close()
	defer device.DeferPanicToError("box.MatchRouteConfig", func(panicErr error) { err = panicErr })

	if err = b.Box.PreStart(); err != nil {
		return "", err
	}
	b.state = 1
	return b.MatchRoute(host, port, network, protocol, inbound, packageName, uid)
}

// MatchRoute checks the running instance's rules against supplied metadata.
// It does not open a connection, resolve DNS or sniff a payload.
func (b *BoxInstance) MatchRoute(host string, port int32, network, protocol, inbound, packageName string, uid int32) (result string, err error) {
	b.access.Lock()
	defer b.access.Unlock()
	defer device.DeferPanicToError("box.MatchRoute", func(panicErr error) { err = panicErr })

	if b.state != 1 {
		return "", errors.New("core not started")
	}
	if port < 1 || port > 65535 || (network != "tcp" && network != "udp") {
		return "", errors.New("invalid port or network")
	}
	destination := M.ParseSocksaddrHostPort(strings.TrimSpace(host), uint16(port)).Unwrap()
	if !destination.IsValid() {
		return "", errors.New("invalid host")
	}
	input := adapter.InboundContext{
		Inbound:     inbound,
		Network:     network,
		Protocol:    protocol,
		Destination: destination,
		Domain:      destination.Fqdn,
	}
	if destination.Addr.Is4() {
		input.IPVersion = 4
	} else if destination.Addr.Is6() {
		input.IPVersion = 6
	}
	if packageName != "" {
		input.ProcessInfo = &adapter.ConnectionOwner{UserId: uid, AndroidPackageNames: []string{packageName}}
	}
	var matched []string
	for index, rule := range b.Router().Rules() {
		input.ResetRuleCache()
		if !rule.Match(&input) {
			continue
		}
		action := rule.Action()
		matched = append(matched, fmt.Sprintf("%d. %s → %s", index+1, rule.String(), action.String()))
		switch action.Type() {
		case C.RuleActionTypeRoute, C.RuleActionTypeBypass, C.RuleActionTypeReject, C.RuleActionTypeHijackDNS:
			return strings.Join(matched, "\n"), nil
		}
	}
	outbound := b.Outbound().Default()
	if outbound == nil {
		return "", errors.New("no default outbound")
	}
	matched = append(matched, "→ "+outbound.Tag())
	return strings.Join(matched, "\n"), nil
}
