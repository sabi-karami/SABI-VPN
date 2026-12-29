//go:build !with_gvisor

package core

import tun "github.com/sagernet/sing-tun"

// Without gVisor there is no stack to start, so nothing to stop.
func leavableTun(dev tun.Tun) (tun.Tun, func()) { return dev, func() {} }
