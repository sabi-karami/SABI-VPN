package relay

import (
	"context"
	"encoding/json"
	"net"
	"strings"
	"time"

	"github.com/sabi-karami/SABI-VPN/mobile/core"
)

// HelperLogins is the phone saying which of its accounts may carry this app's
// own questions while nothing is connected (core/helper.go). Asked when one is
// needed and not before: Firefox's pass is bought for it if the last is old.
//
// Logins answers a JSON object of provider to {"user", "password"}. It is
// called on a thread of Go's, and must not itself wait for anything that asks
// a provider other than Firefox: that question could be waiting for this one.
type HelperLogins interface {
	Logins() string
}

// SetHelper hands the accounts in; nil takes them back.
func SetHelper(h HelperLogins) {
	if h == nil {
		core.SetHelper(nil)
		return
	}
	core.SetHelper(func() core.Logins {
		var got map[string]struct{ User, Password string }
		if json.Unmarshal([]byte(h.Logins()), &got) != nil {
			return nil
		}
		out := core.Logins{}
		for provider, l := range got {
			out[provider] = core.Login{User: l.User, Password: l.Password}
		}
		return out
	})
}

// ForgetHelper is an account having come or gone, or the network being another
// one: what was found out about both no longer holds.
func ForgetHelper() { core.ForgetHelper() }

// LineReaches is whether every one of hosts (spaces between) answers a
// handshake on the line as it is.
func LineReaches(hosts string, timeoutMs int) bool {
	return core.LineReaches(context.Background(), strings.Fields(hosts), ms(timeoutMs))
}

// OpenHelperPage is StartPageProxy for when nothing is connected and the line
// does not reach a sign-in page: a loopback proxy that leaves by an exit of an
// account that already works. Answers its port. Closed by CloseLinePage: a
// window has one of the two.
func OpenHelperPage() (int, error) {
	CloseLinePage()
	ctx, cancel := context.WithTimeout(context.Background(), 25*time.Second)
	defer cancel()
	be := core.NewHelperPage(ctx)
	if be == nil {
		return 0, core.ErrNoHelper
	}
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return 0, err
	}
	p := core.NewLANProxy(be, nil)
	p.LoopbackOnly()
	if err := p.Serve(ln); err != nil {
		return 0, err
	}
	linePageMu.Lock()
	linePage = p
	linePageMu.Unlock()
	return p.Port(), nil
}
