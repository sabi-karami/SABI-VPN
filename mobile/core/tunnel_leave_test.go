//go:build with_gvisor

package core

import (
	"sync"
	"testing"

	"github.com/sagernet/gvisor/pkg/tcpip/link/channel"
	"github.com/sagernet/gvisor/pkg/tcpip/stack"
	tun "github.com/sagernet/sing-tun"
)

// fakeTun is a device whose endpoint writes down what it is attached to.
type fakeTun struct {
	tun.Tun
	ep *fakeEndpoint
}

func (f *fakeTun) WritePacket(*stack.PacketBuffer) (int, error) { return 0, nil }
func (f *fakeTun) NewEndpoint() (stack.LinkEndpoint, stack.NICOptions, error) {
	return f.ep, stack.NICOptions{}, nil
}

type fakeEndpoint struct {
	stack.LinkEndpoint
	mu       sync.Mutex
	attached []bool
}

func (f *fakeEndpoint) Attach(d stack.NetworkDispatcher) {
	f.mu.Lock()
	f.attached = append(f.attached, d != nil)
	f.mu.Unlock()
	f.LinkEndpoint.Attach(d)
}

// Disconnect left the interface up: sing-tun's closing never reached the
// reader. If this fails after an update because nothing is attached twice
// any more, the fix has gone upstream and tunnel_leave.go can go.
func TestTheReaderIsToldToStop(t *testing.T) {
	inner := &fakeEndpoint{LinkEndpoint: channel.New(8, 1500, "")}
	dev, leave := leavableTun(&fakeTun{ep: inner})
	ep, _, err := dev.(tun.GVisorTun).NewEndpoint()
	if err != nil {
		t.Fatal(err)
	}
	filter := &tun.LinkEndpointFilter{LinkEndpoint: ep}
	filter.Attach(nil) // wrapped, so not nil by the time it arrives
	leave()
	filter.Attach(nil) // the stack's own closing
	leave()

	inner.mu.Lock()
	defer inner.mu.Unlock()
	if len(inner.attached) != 2 || !inner.attached[0] || inner.attached[1] {
		t.Fatalf("attached %v, want something and then nil, once", inner.attached)
	}
}
