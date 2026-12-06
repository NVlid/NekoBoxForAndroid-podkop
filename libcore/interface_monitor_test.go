package libcore

import (
	"reflect"
	"testing"

	"github.com/sagernet/sing/common/control"
)

func TestAndroidInterfaceMonitorReportsNetworkState(t *testing.T) {
	UpdateDefaultInterface("wlan0", 10)
	t.Cleanup(func() { UpdateDefaultInterface("", 0) })

	monitor := &androidInterfaceMonitor{}
	if err := monitor.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = monitor.Close() })
	if current := monitor.DefaultInterface(); current == nil || current.Name != "wlan0" || current.Index != 10 {
		t.Fatalf("initial interface: %+v", current)
	}

	var changes []string
	element := monitor.RegisterCallback(func(_ *control.Interface, _ int) {
		if current := monitor.DefaultInterface(); current != nil {
			changes = append(changes, current.Name)
		} else {
			changes = append(changes, "")
		}
	})
	UpdateDefaultInterface("wlan0", 10)
	UpdateDefaultInterface("", 0)
	UpdateDefaultInterface("rmnet0", 20)
	monitor.UnregisterCallback(element)
	UpdateDefaultInterface("", 0)

	if want := []string{"", "rmnet0"}; !reflect.DeepEqual(changes, want) {
		t.Fatalf("interface changes = %q; want %q", changes, want)
	}
}
