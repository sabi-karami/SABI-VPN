package relay

import (
	"net"
	"sync"

	"github.com/sabi-karami/SABI-VPN/mobile/core"
)

var (
	linePageMu sync.Mutex
	linePage   *core.LANProxy
)

// OpenLinePage is StartPageProxy for when nothing is connected: a loopback
// proxy for Firefox's sign-in page that still goes out on the line, but finds
// Mozilla's addresses without trusting the phone's resolver (core/linepage.go).
// Answers its port. Already open: the old one is replaced.
func OpenLinePage() (int, error) {
	CloseLinePage()
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return 0, err
	}
	p := core.NewLANProxy(core.NewLinePage(), nil)
	p.LoopbackOnly()
	if err := p.Serve(ln); err != nil {
		return 0, err
	}
	linePageMu.Lock()
	linePage = p
	linePageMu.Unlock()
	return p.Port(), nil
}

// CloseLinePage closes it. Safe when it is not open.
func CloseLinePage() {
	linePageMu.Lock()
	p := linePage
	linePage = nil
	linePageMu.Unlock()
	if p != nil {
		p.Close()
	}
}
