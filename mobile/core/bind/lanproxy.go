package relay

import (
	"encoding/json"
	"errors"
	"net"

	"github.com/sabi-karami/SABI-VPN/mobile/core"
)

// Sharing the connection with other devices on the same network, across the
// bridge. What it does and why is lanproxy.go's story in core; this is only
// the calls the screen needs.

type lanState struct {
	On      bool     `json:"on"`
	Port    int      `json:"port"`
	Addrs   []string `json:"addrs"`
	Clients int      `json:"clients"`
	// Who has been answered about, and who is waiting for an answer.
	Guests []core.Guest `json:"guests"`
	Asking []core.Guest `json:"asking"`
}

// Kept here and not in the Client: a tunnel that is brought up again is
// still the same sharing, and nobody should be asked twice.
var shareGuests = core.NewGuests()

// AnswerLANGuest lets a device in or turns it away, at once. False when
// nobody by that id is waiting or known.
func AnswerLANGuest(id string, ok bool) bool { return shareGuests.Answer(id, ok) }

// ForgetLANGuest takes a device off the list; it is asked about if it returns.
func ForgetLANGuest(id string) { shareGuests.Forget(id) }

// ForgetLANGuests is for when sharing is turned off.
func ForgetLANGuests() { shareGuests.Clear() }

// StartLANShare starts the proxy on port and answers with where to point the
// other device: {"addrs":["192.168.1.23", ...],"port":8877}. Each device
// that uses it waits until AnswerLANGuest has let it in.
//
// An error when no tunnel is up - there would be nothing to share - or when
// the port is taken. Already sharing: the old one is replaced, so changing
// the port is the same call.
func (c *Client) StartLANShare(port int) (string, error) {
	if port < 1 || port > 65535 {
		return "", errors.New("that is not a port")
	}
	c.mu.Lock()
	t, old := c.tunnel, c.lan
	c.lan = nil
	c.mu.Unlock()
	if old != nil {
		old.Close()
	}
	if t == nil {
		return "", errors.New("no tunnel is up")
	}
	be := t.LANBackend()
	if be == nil {
		return "", errors.New("sharing needs a tunnel, which this platform does not have")
	}
	p := core.NewLANProxy(be, shareGuests)
	if err := p.Start(port); err != nil {
		return "", err
	}

	c.mu.Lock()
	if c.tunnel != t {
		// The tunnel went away while the port was being opened.
		c.mu.Unlock()
		p.Close()
		return "", errors.New("the tunnel stopped")
	}
	c.lan = p
	c.mu.Unlock()

	out, _ := json.Marshal(struct {
		Addrs []string `json:"addrs"`
		Port  int      `json:"port"`
	}{core.LocalAddrs(), p.Port()})
	return string(out), nil
}

// StopLANShare stops sharing. Safe when it is not on.
func (c *Client) StopLANShare() {
	c.mu.Lock()
	p := c.lan
	c.lan = nil
	c.mu.Unlock()
	if p != nil {
		p.Close()
	}
}

// LANShareJSON is {"on":bool,"port":n,"addrs":[...],"clients":n,
// "guests":[...],"asking":[...]} - cheap enough to ask every second.
func (c *Client) LANShareJSON() string {
	c.mu.Lock()
	p := c.lan
	c.mu.Unlock()
	st := lanState{Addrs: []string{}, Guests: []core.Guest{}, Asking: []core.Guest{}}
	if p != nil {
		st.On, st.Port, st.Clients = true, p.Port(), p.Clients()
		st.Addrs = core.LocalAddrs()
		st.Guests, st.Asking = shareGuests.List()
	}
	b, _ := json.Marshal(st)
	return string(b)
}

// StartPageProxy opens a proxy for one window of this app's own - a provider's
// sign-in page - and answers its port: 127.0.0.1:port speaks HTTP and SOCKS5,
// and whatever reaches it leaves by the way out that is carrying now.
//
// This is the one thing the app cannot do for itself. Android leaves this
// process out of its own tunnel (it has to, or the socket to the exit would
// loop), so a WebView here goes out on the bare line - the very line that
// cannot reach NordVPN, which is why someone is using SABI-VPN to sign in. The
// API calls already get through (core.Fetch goes via the live way); a page
// has no such hook, so it is handed a proxy to point at instead.
//
// Loopback only: nothing but this device can ask, and nothing of
// the LAN share's settings (port, who may join) is touched, so
// signing in does not depend on, or disturb, whether sharing is on.
//
// An error when no tunnel is up - there is nothing for a page to borrow - or
// when this platform has no tunnel at all. Already open: the old one is
// replaced, so a second window never inherits the first one's port.
func (c *Client) StartPageProxy() (int, error) {
	c.mu.Lock()
	t, old := c.tunnel, c.page
	c.page = nil
	c.mu.Unlock()
	if old != nil {
		old.Close()
	}
	if t == nil {
		return 0, errors.New("no tunnel is up")
	}
	be := t.LANBackend()
	if be == nil {
		return 0, errors.New("a page proxy needs a tunnel, which this platform does not have")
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

	c.mu.Lock()
	if c.tunnel != t {
		// The tunnel went away while the port was being opened.
		c.mu.Unlock()
		p.Close()
		return 0, errors.New("the tunnel stopped")
	}
	c.page = p
	c.mu.Unlock()
	return p.Port(), nil
}

// StopPageProxy closes the page's proxy. Safe when it is not open.
func (c *Client) StopPageProxy() {
	c.mu.Lock()
	p := c.page
	c.page = nil
	c.mu.Unlock()
	if p != nil {
		p.Close()
	}
}
