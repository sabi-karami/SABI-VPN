package core

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"os"
	"sync/atomic"
	"testing"
	"time"
)

const cdnHost = "cdn.accounts.firefox.com"

func fakeLine(system, doh []string, good string) (*linePage, *atomic.Int32, chan string) {
	parse := func(in []string) (out []netip.Addr) {
		for _, s := range in {
			out = append(out, netip.MustParseAddr(s))
		}
		return
	}
	var probes atomic.Int32
	dialled := make(chan string, 32)
	l := NewLinePage().(*linePage)
	l.system = func(context.Context, string) []netip.Addr { return parse(system) }
	l.doh = func(context.Context, string) []netip.Addr { return parse(doh) }
	l.probe = func(_ context.Context, _, ip string) error {
		probes.Add(1)
		if ip == good {
			return nil
		}
		return errors.New("not Mozilla")
	}
	l.dial = func(_ context.Context, target string) (net.Conn, error) {
		dialled <- target
		a, _ := net.Pipe()
		return a, nil
	}
	return l, &probes, dialled
}

func TestLinePageFindsAnAddressThatProvesItself(t *testing.T) {
	known := linePageHosts[cdnHost][0]
	for _, c := range []struct {
		name        string
		system, doh []string
		good, want  string
	}{
		{"the resolver is honest", []string{"5.5.5.5"}, nil, "5.5.5.5", "5.5.5.5:443"},
		{"the resolver points at the censor", []string{"10.10.34.35"}, nil, known, known + ":443"},
		{"the resolver points at a public block page", []string{"6.6.6.6"}, nil, known, known + ":443"},
		{"the resolver says nothing", nil, nil, known, known + ":443"},
		{"Mozilla moved and only DoH knows", nil, []string{"7.7.7.7"}, "7.7.7.7", "7.7.7.7:443"},
		{"nothing proves itself", []string{"6.6.6.6"}, nil, "none", cdnHost + ":443"},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			l, _, dialled := fakeLine(c.system, c.doh, c.good)
			conn, err := l.DialStraight(context.Background(), cdnHost+":443", 10*time.Second)
			if err != nil {
				t.Fatal(err)
			}
			conn.Close()
			if got := <-dialled; got != c.want {
				t.Fatalf("dialled %s, want %s", got, c.want)
			}
		})
	}
}

// The page opens a dozen connections at once; one search serves them all.
func TestLinePageSearchesOnce(t *testing.T) {
	l, probes, dialled := fakeLine([]string{"5.5.5.5"}, nil, "5.5.5.5")
	for i := 0; i < 12; i++ {
		go l.DialStraight(context.Background(), cdnHost+":443", 10*time.Second)
	}
	for i := 0; i < 12; i++ {
		if got := <-dialled; got != "5.5.5.5:443" {
			t.Fatal(got)
		}
	}
	if n := probes.Load(); n != 1 {
		t.Fatalf("%d probes, want 1", n)
	}
}

func TestLinePageLeavesOtherHostsAlone(t *testing.T) {
	l, probes, dialled := fakeLine(nil, nil, "none")
	if _, err := l.DialStraight(context.Background(), "example.com:443", time.Second); err != nil {
		t.Fatal(err)
	}
	if got := <-dialled; got != "example.com:443" || probes.Load() != 0 {
		t.Fatalf("dialled %s after %d probes", got, probes.Load())
	}
}

// The live half: with a resolver that lies about every host, the addresses
// written here still prove themselves, against the embedded roots and all.
func TestLinePageKnownAddressesLive(t *testing.T) {
	if os.Getenv("RELAY_LIVE") == "" {
		t.Skip("set RELAY_LIVE=1 to ask Mozilla's servers")
	}
	for host, known := range linePageHosts {
		l := NewLinePage().(*linePage)
		l.system = func(context.Context, string) []netip.Addr {
			return []netip.Addr{netip.MustParseAddr("10.10.34.35")}
		}
		l.doh = func(context.Context, string) []netip.Addr { return nil }
		if ip := l.search(host); ip == "" {
			t.Errorf("%s: none of %v answered as it", host, known)
		} else {
			t.Logf("%s at %s", host, ip)
		}
	}
}
