//go:build with_gvisor

package core

import (
	"sync/atomic"
	"time"

	"github.com/sagernet/gvisor/pkg/tcpip/stack"
	tun "github.com/sagernet/sing-tun"
)

// leavable is a tun device whose reader can be told to stop.
//
// sing-tun means to do that itself: closing its stack attaches nil to the
// link endpoint, which is gVisor's word for "this is being removed". But it
// has a filter of its own round the endpoint (stack_gvisor_filter.go), and
// that wraps the nil in a filter like any other, so the endpoint never hears
// it (v0.9.0-beta.4). Its reader stays asleep on the descriptor, and a
// descriptor somebody sleeps on is not let go of by closing it: the interface
// stayed up after Disconnect, taking every packet of the phone's, until the
// first of them woke the reader and was lost.
type leavable struct {
	tun.GVisorTun
	ep atomic.Pointer[leavingEndpoint]
}

func leavableTun(dev tun.Tun) (tun.Tun, func()) {
	g, ok := dev.(tun.GVisorTun)
	if !ok {
		return dev, func() {}
	}
	l := &leavable{GVisorTun: g}
	return l, l.leave
}

func (l *leavable) NewEndpoint() (stack.LinkEndpoint, stack.NICOptions, error) {
	ep, opts, err := l.GVisorTun.NewEndpoint()
	if err != nil {
		return ep, opts, err
	}
	le := &leavingEndpoint{LinkEndpoint: ep}
	l.ep.Store(le)
	return le, opts, nil
}

// leave stops the reader and waits for it, though not for long: one busy
// with a packet ends when the stack it is handing it to is closed.
func (l *leavable) leave() {
	ep := l.ep.Load()
	if ep == nil || ep.left.Swap(true) {
		return
	}
	done := make(chan struct{})
	go func() {
		ep.LinkEndpoint.Attach(nil)
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(time.Second):
	}
}

type leavingEndpoint struct {
	stack.LinkEndpoint
	left atomic.Bool
}

// Attach after leaving is the stack's own closing: the filter round a nil,
// which would start the reader again.
func (e *leavingEndpoint) Attach(d stack.NetworkDispatcher) {
	if !e.left.Load() {
		e.LinkEndpoint.Attach(d)
	}
}
