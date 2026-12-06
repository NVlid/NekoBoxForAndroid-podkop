package libcore

import (
	"sync"

	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/control"
	"github.com/sagernet/sing/common/x/list"
)

var androidInterfaces = struct {
	sync.Mutex
	current  *control.Interface
	monitors map[*androidInterfaceMonitor]struct{}
}{monitors: make(map[*androidInterfaceMonitor]struct{})}

// UpdateDefaultInterface receives updates from Android's ConnectivityManager.
// An empty name reports that no upstream network is available.
func UpdateDefaultInterface(name string, index int32) {
	androidInterfaces.Lock()
	previous := androidInterfaces.current
	if (previous == nil && name == "") ||
		(previous != nil && previous.Name == name && previous.Index == int(index)) {
		androidInterfaces.Unlock()
		return
	}
	var current *control.Interface
	if name != "" {
		current = &control.Interface{Name: name, Index: int(index)}
	}
	androidInterfaces.current = current
	var callbacks []tun.DefaultInterfaceUpdateCallback
	for monitor := range androidInterfaces.monitors {
		callbacks = append(callbacks, monitor.callbacks.Array()...)
	}
	androidInterfaces.Unlock()
	for _, callback := range callbacks {
		callback(current, 0)
	}
}

type androidInterfaceMonitor struct {
	callbacks list.List[tun.DefaultInterfaceUpdateCallback]
	tunNames  []string
}

func (s *androidInterfaceMonitor) Start() error {
	androidInterfaces.Lock()
	androidInterfaces.monitors[s] = struct{}{}
	androidInterfaces.Unlock()
	return nil
}

func (s *androidInterfaceMonitor) Close() error {
	androidInterfaces.Lock()
	delete(androidInterfaces.monitors, s)
	androidInterfaces.Unlock()
	return nil
}

func (s *androidInterfaceMonitor) DefaultInterface() *control.Interface {
	androidInterfaces.Lock()
	defer androidInterfaces.Unlock()
	return androidInterfaces.current
}

func (s *androidInterfaceMonitor) OverrideAndroidVPN() bool {
	return false
}

func (s *androidInterfaceMonitor) AndroidVPNEnabled() bool {
	return false
}

func (s *androidInterfaceMonitor) RegisterCallback(callback tun.DefaultInterfaceUpdateCallback) *list.Element[tun.DefaultInterfaceUpdateCallback] {
	androidInterfaces.Lock()
	defer androidInterfaces.Unlock()
	return s.callbacks.PushBack(callback)
}

func (s *androidInterfaceMonitor) UnregisterCallback(element *list.Element[tun.DefaultInterfaceUpdateCallback]) {
	androidInterfaces.Lock()
	s.callbacks.Remove(element)
	androidInterfaces.Unlock()
}

func (s *androidInterfaceMonitor) RegisterMyInterface(interfaceName string) {
	androidInterfaces.Lock()
	s.tunNames = append(s.tunNames, interfaceName)
	androidInterfaces.Unlock()
}

func (s *androidInterfaceMonitor) MyInterfaces() []string {
	androidInterfaces.Lock()
	defer androidInterfaces.Unlock()
	return append([]string(nil), s.tunNames...)
}
