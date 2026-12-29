package core

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"sync/atomic"
	"time"
)

// Four ways to reach a provider's API from a line that is filtering it.
//
// The order is the point: through whatever is already carrying traffic, then
// straight at it, then through an exit of an account that already works
// (helper.go), then at an address found over DNS-over-HTTPS with the name
// still on the handshake. The desktop has the first, second and fourth.
//
// That last one is the opposite of what exit.go does, and deliberately.
// exit.go goes to great trouble to prove a name without ever sending it,
// because announcing *.prod.surfshark.com gets the handshake killed on the
// way out. Here the name has to be sent: a CDN routes on SNI and will hand
// back somebody else's certificate without it. Two opposite decisions, one
// package, each right for its own reason.

// live is whatever is carrying traffic right now, or nothing.
//
// Set when a tunnel opens and cleared when it closes, so that a fetch which
// happens to run while the VPN is up goes through it. On Android that is not
// automatic: the app excludes itself from its own tunnel, which is right for
// the socket that dials the exit and wrong for everything else.
var live atomic.Pointer[liveBox]

// liveBox holds the Way. An atomic.Value refuses a second concrete type, and
// a way out is an Exit one moment and a TunnelServer the next - storing the
// typed nil an Exit-shaped Value expected, on disconnecting from the user's
// own server, panicked and took the app down.
type liveBox struct{ w Way }

// SetLive says what is carrying traffic now. Called when a tunnel opens and
// again with nil when it closes.
func SetLive(w Way) {
	// Up or down, what the line refused a moment ago is asked again.
	lineDead.Clear()
	if w == nil {
		live.Store(nil)
		return
	}
	live.Store(&liveBox{w})
}

// LiveWay is what is carrying, or nil.
func LiveWay() Way {
	b := live.Load()
	if b == nil {
		return nil
	}
	return b.w
}

// Route is one way of asking, and a name for it that can go in a log line.
type Route struct {
	How    string
	Client *http.Client
}

// through builds a client that dials every address through a Way.
func through(w Way, timeout time.Duration) *http.Client {
	return &http.Client{
		Timeout: timeout,
		Transport: &http.Transport{
			Proxy: nil,
			DialContext: func(_ context.Context, _, addr string) (net.Conn, error) {
				conn, spare, err := w.Open(addr, timeout)
				if err != nil {
					return nil, err
				}
				if len(spare) > 0 {
					conn.Close()
					return nil, errors.New("the exit spoke before it was asked to")
				}
				return conn, nil
			},
			TLSHandshakeTimeout: timeout,
			DisableKeepAlives:   true,
		},
	}
}

// throughFew is through for a run of small questions to the same few hosts:
// their connections are kept and shared, a handful to each. Every one of them
// is a sign-in to the exit, and hundreds in a minute is what gets an account
// turned away.
func throughFew(w Way, timeout time.Duration) *http.Client {
	c := through(w, timeout)
	tr := c.Transport.(*http.Transport)
	tr.DisableKeepAlives = false
	tr.MaxConnsPerHost = 3
	tr.MaxIdleConnsPerHost = 3
	tr.IdleConnTimeout = 30 * time.Second
	return c
}

// direct is an ordinary client that ignores any system proxy.
func direct(timeout time.Duration) *http.Client { return directWithin(timeout, timeout) }

// lineSetup is how long the line has to get as far as a handshake before the
// next way is tried. A filter that drops rather than refuses would otherwise
// use up the whole deadline, and leave nothing for the ways that work.
const lineSetup = 7 * time.Second

// directWithin is direct with its own limit on getting connected. The answer
// may still take all of timeout.
func directWithin(setup, timeout time.Duration) *http.Client {
	setup = min(setup, timeout)
	return &http.Client{
		Timeout: timeout,
		Transport: &http.Transport{
			Proxy: nil,
			DialContext: (&net.Dialer{
				Timeout: setup, Control: dialControl,
			}).DialContext,
			TLSHandshakeTimeout: setup,
			DisableKeepAlives:   true,
		},
	}
}

// viaAddress dials one address while still calling the site by its name.
//
// The certificate is checked against the hostname and the handshake announces
// it, so this is an ordinary HTTPS request that has simply been told where to
// go. What it works around is a resolver that lies, not a certificate that
// does not match.
func viaAddress(host, address string, timeout time.Duration) *http.Client {
	return &http.Client{
		Timeout: timeout,
		Transport: &http.Transport{
			Proxy: nil,
			DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
				_, port, err := net.SplitHostPort(addr)
				if err != nil {
					port = "443"
				}
				d := &net.Dialer{Timeout: timeout, Control: dialControl}
				return d.DialContext(ctx, network, net.JoinHostPort(address, port))
			},
			TLSClientConfig:     &tls.Config{ServerName: host},
			TLSHandshakeTimeout: timeout,
			DisableKeepAlives:   true,
		},
	}
}

// Routes is every way worth trying to reach one host, in order, handed out
// one at a time.
//
// One at a time is the point. The last routes need a DoH lookup, and on this
// line the resolvers are a dead socket: asked up front, the lookup sat out the
// whole deadline before the tunnel was tried, and the tunnel then failed at
// once on a context that had already run out. Connected or not, a sign-in on
// the phone looked exactly like the line with nothing in front of it. So the
// lookup happens only when the tunnel and the direct line have both failed -
// and when something is carrying, it goes through that too.
//
// The lookup is itself pinned - see doh.go. Asked for cloudflare-dns.com by
// name, this line answers 10.10.34.35, which is the address the top-level
// README opens with, aimed at the resolver that exists to escape it.
func Routes(ctx context.Context, host string, timeout time.Duration) func() (Route, bool) {
	var queue []Route
	w := LiveWay()
	line := Route{How: "direct", Client: directWithin(lineSetup, timeout)}
	switch {
	case w != nil:
		queue = append(queue, Route{How: "tunnel", Client: through(w, timeout)}, line)
	// Not Firefox's pass: the helper asks for that one itself, and the two
	// would wait for each other.
	case host != fxGuardHost && helperMay():
		borrow := Route{How: "helper", Client: through(borrowed{}, timeout)}
		if queue = append(queue, line, borrow); lineDead.Is(host) {
			queue = []Route{borrow, line}
		}
	default:
		queue = append(queue, line)
	}
	looked := false

	return func() (Route, bool) {
		if len(queue) == 0 && !looked {
			looked = true
			asker := directWithin(lineSetup, timeout)
			if w != nil {
				asker = through(w, timeout)
			}
			// Two of its three addresses can be dead sockets as well.
			ctx, cancel := context.WithTimeout(ctx, 2*lineSetup)
			defer cancel()
			if addrs, err := Resolve(ctx, asker, "cloudflare", host); err == nil {
				for _, a := range addrs {
					queue = append(queue, Route{
						How:    "pinned " + a.String(),
						Client: viaAddress(host, a.String(), timeout),
					})
				}
			}
		}
		if len(queue) == 0 {
			return Route{}, false
		}
		r := queue[0]
		queue = queue[1:]
		return r, true
	}
}

// ErrNoRoute is every way tried and none of them answering.
var ErrNoRoute = errors.New("nothing could reach it from this line")

// Fetch asks one question over whichever route answers first.
//
// An HTTP error is still an answer: these APIs put their refusals in a JSON
// body with a 403 on it, and a caller that only accepted 200 would report
// "unreachable" for "wrong password". What is not an answer is a body that is
// not JSON at all - that is the block page this line serves in place of the
// site, and the next route is worth trying.
func Fetch(
	ctx context.Context, host, url, method string,
	headers map[string]string, body []byte, timeout time.Duration,
) (status int, text []byte, err error) {
	status, _, text, err = fetchAll(ctx, host, url, method, headers, body, timeout)
	return status, text, err
}

// fetchAll is Fetch with the answer's headers.
func fetchAll(
	ctx context.Context, host, url, method string,
	headers map[string]string, body []byte, timeout time.Duration,
) (status int, answered http.Header, text []byte, err error) {

	var last, viaTunnel error
	lineFailed := false
	next := Routes(ctx, host, timeout)
	for {
		route, ok := next()
		if !ok {
			break
		}
		var reader io.Reader
		if body != nil {
			reader = strings.NewReader(string(body))
		}
		req, mkErr := http.NewRequestWithContext(ctx, method, url, reader)
		if mkErr != nil {
			return 0, nil, nil, mkErr
		}
		for k, v := range headers {
			req.Header.Set(k, v)
		}

		status, answered, got, tryErr := try(route.Client, req, host)
		if tryErr == nil {
			if route.How == "helper" && lineFailed {
				lineDead.Mark(host)
			}
			return status, answered, got, nil
		}
		if route.How == "helper" && errors.Is(tryErr, ErrNoHelper) {
			continue // there was nobody to ask: what the line said stands
		}
		last = tryErr
		switch route.How {
		case "tunnel":
			viaTunnel = tryErr
		case "direct":
			lineFailed = true
		}
	}
	// When something was carrying, what it said is the answer worth showing:
	// the direct line failing is what this line always does, and reporting
	// that alone reads as though the connection was never asked.
	if viaTunnel != nil {
		return 0, nil, nil, fmt.Errorf("through the connection that is up: %w", viaTunnel)
	}
	if last == nil {
		last = ErrNoRoute
	}
	return 0, nil, nil, last
}

// try is one route asked once: its answer, or why it is not one.
func try(client *http.Client, req *http.Request, host string) (int, http.Header, []byte, error) {
	resp, err := client.Do(req)
	if err != nil {
		return 0, nil, nil, err
	}
	// Proton's server list is the long one: past 4 MB.
	got, err := io.ReadAll(io.LimitReader(resp.Body, 32<<20))
	resp.Body.Close()
	if err != nil {
		return 0, nil, nil, err
	}
	// Some calls that only do something answer with nothing at all. Taking
	// that for a block page would send them again by the next route.
	if len(got) == 0 && (resp.StatusCode == http.StatusNoContent ||
		req.Method == http.MethodPost && resp.StatusCode/100 == 2) {
		return resp.StatusCode, resp.Header, got, nil
	}
	// A block page is HTML with a 200 on it, and it is not this site
	// answering. Anything that parses as JSON is, whatever its status.
	if !looksJSON(got) {
		return 0, nil, nil, errors.New("a block page came back rather than " + host)
	}
	return resp.StatusCode, resp.Header, got, nil
}

func looksJSON(body []byte) bool {
	for _, b := range body {
		switch b {
		case ' ', '\t', '\r', '\n':
			continue
		case '{', '[':
			return true
		default:
			return false
		}
	}
	return false
}
