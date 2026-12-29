package core

import (
	"context"
	"crypto/tls"
	"errors"
	"net"
	"net/netip"
	"sync"
	"time"
)

// Firefox's sign-in page on the bare line, before anything is connected.
//
// The page is served from two networks: the document and the account API from
// Fastly, and every script and stylesheet - the sign-in form itself - from
// cdn.accounts.firefox.com, on Google Cloud. A line whose resolver answers for
// the first and lies about, or drops, the second shows an empty page titled
// "Mozilla accounts". A browser with a resolver of its own gets through on the
// same line; a WebView has only the phone's.
//
// So the window is given a loopback proxy whose connections still leave on
// the line, but which finds Mozilla's addresses for itself: the phone's
// resolver first, then the addresses Mozilla is known to use, then DoH. An
// address counts only once it has completed a TLS handshake with a certificate
// for the name, which neither a block page nor a stale address can do.
//
// What this cannot help is a line that filters the name in the handshake or
// drops the address itself; only a way out does.

// linePageHosts is where the page's own hosts were on 2026-12-26. They are
// tried after the phone's resolver, so one going stale costs a failed
// handshake and nothing else.
var linePageHosts = map[string][]string{
	"accounts.firefox.com":         {"151.101.1.91", "151.101.65.91"},
	"api.accounts.firefox.com":     {"151.101.1.91", "151.101.65.91"},
	"profile.accounts.firefox.com": {"151.101.1.91", "151.101.65.91"},
	"oauth.accounts.firefox.com":   {"151.101.1.91", "151.101.65.91"},
	"cdn.accounts.firefox.com":     {"34.128.179.33"},
}

const (
	linePageHeadStart = 700 * time.Millisecond
	linePageProbe     = 5 * time.Second
	linePageSearch    = 9 * time.Second
)

// linePage is the LANBackend behind that proxy: everything goes straight.
type linePage struct {
	// Overridable in tests.
	system func(context.Context, string) []netip.Addr
	doh    func(context.Context, string) []netip.Addr
	probe  func(ctx context.Context, host, ip string) error
	dial   func(ctx context.Context, target string) (net.Conn, error)

	mu    sync.Mutex
	found map[string]*lineSearch
}

// lineSearch is one name's search, shared by every connection waiting on it.
type lineSearch struct {
	done chan struct{}
	ip   string
}

// NewLinePage is the backend for a sign-in window with nothing connected.
func NewLinePage() LANBackend {
	return &linePage{
		system: func(ctx context.Context, host string) []netip.Addr {
			got, _ := net.DefaultResolver.LookupNetIP(ctx, "ip4", host)
			return got
		},
		doh: func(ctx context.Context, host string) []netip.Addr {
			got, _ := Resolve(ctx, direct(3*time.Second), "cloudflare", host)
			return got
		},
		probe: func(ctx context.Context, host, ip string) error {
			d := tls.Dialer{
				NetDialer: &net.Dialer{Control: dialControl},
				Config:    &tls.Config{ServerName: host, RootCAs: exitRoots()},
			}
			c, err := d.DialContext(ctx, "tcp4", net.JoinHostPort(ip, "443"))
			if err != nil {
				return err
			}
			return c.Close()
		},
		dial: func(ctx context.Context, target string) (net.Conn, error) {
			d := net.Dialer{Control: dialControl}
			return d.DialContext(ctx, "tcp", target)
		},
		found: map[string]*lineSearch{},
	}
}

func (*linePage) Open(string, time.Duration) (net.Conn, []byte, error) {
	return nil, nil, errors.New("nothing is connected")
}

func (*linePage) Straight(string) bool { return true }

func (*linePage) Hosts() *Hosts { return nil }

func (l *linePage) DialStraight(ctx context.Context, target string, timeout time.Duration) (net.Conn, error) {
	ctx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	host, port, err := net.SplitHostPort(target)
	if err != nil {
		return nil, err
	}
	if _, ours := linePageHosts[host]; ours && port == "443" {
		if ip := l.address(ctx, host); ip != "" {
			return l.dial(ctx, net.JoinHostPort(ip, port))
		}
	}
	// Not one of the page's own, or no address proved itself: by name, as the
	// WebView would have gone.
	return l.dial(ctx, target)
}

// address is a proven address for host, or "". The first connection searches
// and the rest of the page's wait for it; a search that found nothing is
// forgotten, so reloading the page looks again.
func (l *linePage) address(ctx context.Context, host string) string {
	l.mu.Lock()
	s := l.found[host]
	if s == nil {
		s = &lineSearch{done: make(chan struct{})}
		l.found[host] = s
		go func() {
			s.ip = l.search(host)
			if s.ip == "" {
				l.mu.Lock()
				delete(l.found, host)
				l.mu.Unlock()
			}
			close(s.done)
		}()
	}
	l.mu.Unlock()
	select {
	case <-s.done:
		return s.ip
	case <-ctx.Done():
		return ""
	}
}

func (l *linePage) search(host string) string {
	ctx, cancel := context.WithTimeout(context.Background(), linePageSearch)
	defer cancel()

	var (
		mu    sync.Mutex
		tried = map[string]bool{}
		wg    sync.WaitGroup
		won   = make(chan string, 1)
	)
	try := func(ip string) {
		mu.Lock()
		again := tried[ip]
		tried[ip] = true
		mu.Unlock()
		if again {
			return
		}
		wg.Add(1)
		go func() {
			defer wg.Done()
			pctx, stop := context.WithTimeout(ctx, linePageProbe)
			defer stop()
			if l.probe(pctx, host, ip) == nil {
				select {
				case won <- ip:
				default:
				}
			}
		}()
	}
	tryAll := func(addrs []netip.Addr) {
		for _, a := range addrs {
			// 10.10.34.x and friends: the resolver answering for a censor.
			if a = a.Unmap(); IsPublic(a) {
				try(a.String())
			}
		}
	}

	wg.Add(2)
	go func() { defer wg.Done(); tryAll(l.system(ctx, host)) }()
	go func() {
		defer wg.Done()
		select {
		case <-time.After(linePageHeadStart):
		case <-ctx.Done():
			return
		}
		for _, ip := range linePageHosts[host] {
			try(ip)
		}
		tryAll(l.doh(ctx, host))
	}()
	none := make(chan struct{})
	go func() { wg.Wait(); close(none) }()

	select {
	case ip := <-won:
		return ip
	case <-none:
		// The last probe may have won as it finished.
		select {
		case ip := <-won:
			return ip
		default:
			return ""
		}
	case <-ctx.Done():
		return ""
	}
}
