package libcore

import (
	"strings"
	"testing"
)

func TestMatchRouteConfig(t *testing.T) {
	const config = `{
		"outbounds": [{"type":"direct","tag":"direct"}],
		"route": {
			"rules": [{"domain_suffix":["example.org"],"action":"reject"}],
			"final":"direct"
		}
	}`
	for host, expected := range map[string]string{
		"www.example.org": "reject",
		"192.0.2.1":       "→ direct",
	} {
		t.Run(host, func(t *testing.T) {
			result, err := MatchRouteConfig(config, nil, host, 443, "tcp", "", "mixed-in", "", -1)
			if err != nil {
				t.Fatal(err)
			}
			if !strings.Contains(result, expected) {
				t.Errorf("expected %q in route match, got %q", expected, result)
			}
		})
	}
}
