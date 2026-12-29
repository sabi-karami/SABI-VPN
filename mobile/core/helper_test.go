package core

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

// lent signs this phone in to accounts, with n pinned exits of each provider.
func lent(t *testing.T, logins Logins, n int) *int {
	t.Helper()
	atHome(t)
	SetLive(nil)
	mark := map[string]string{"firefox": ".fx.", "nordvpn": ".nv.", "windscribe": ".ws.", "surfshark": ".", "proton": ".pv.443."}
	block := 0
	for p := range mark {
		block++
		for i := range n {
			ip := fmt.Sprintf("203.0.%d.%d", 114+block, i+1)
			host := fmt.Sprintf("%s%d.example", p, i)
			text := fmt.Sprintf("#   %s -> %s\nremote %s 443\n", host, ip, ip)
			if err := os.WriteFile(filepath.Join(PinnedDir(), "de-ber"+mark[p]+host+"_"+ip+".ovpn"), []byte(text), 0o644); err != nil {
				t.Fatal(err)
			}
		}
	}
	asked := 0
	SetHelper(func() Logins { asked++; return logins })
	t.Cleanup(func() { SetHelper(nil) })
	return &asked
}

// asking stands in for signing in to an exit, and keeps who was asked.
func asking(t *testing.T, takes func(Server) bool) func() []string {
	var mu sync.Mutex
	var asked []string
	at, most := 0, 0
	was := helperTry
	helperTry = func(s Server, _ Login, _ time.Duration) (time.Duration, error) {
		mu.Lock()
		asked = append(asked, s.Provider)
		if at++; at > most {
			most = at
		}
		mu.Unlock()
		time.Sleep(5 * time.Millisecond)
		mu.Lock()
		at--
		mu.Unlock()
		if takes(s) {
			return time.Millisecond, nil
		}
		return 0, errors.New(REFUSED)
	}
	t.Cleanup(func() {
		helperTry = was
		if most > helperWidth {
			t.Errorf("%d exits were asked at once", most)
		}
	})
	return func() []string { mu.Lock(); defer mu.Unlock(); return append([]string(nil), asked...) }
}

func TestTheHelperIsFirefoxFirst(t *testing.T) {
	lent(t, Logins{"firefox": {"bearer", "p"}, "nordvpn": {"u", "p"}, "surfshark": {"u", "p"}}, 8)
	who := asking(t, func(Server) bool { return true })
	if HelperWay(context.Background()) == nil {
		t.Fatal("nobody was found")
	}
	for _, p := range who() {
		if p != "firefox" {
			t.Fatalf("asked %v", who())
		}
	}
}

// An account that turns every one of its exits' askers away is asked a few
// times, not once for each of its hundreds of servers; and Proton never.
func TestTheHelperAsksAFewOfEach(t *testing.T) {
	asked := lent(t, Logins{"firefox": {"b", "p"}, "nordvpn": {"u", "p"}, "proton": {"u", "p"}}, 30)
	who := asking(t, func(Server) bool { return false })
	if HelperWay(context.Background()) != nil {
		t.Fatal("found one")
	}
	count := map[string]int{}
	for _, p := range who() {
		count[p]++
	}
	if count["firefox"] != helperEach || count["nordvpn"] != helperEach || len(count) != 2 {
		t.Fatalf("asked %v", count)
	}
	// And is then left alone for a while.
	if HelperWay(context.Background()) != nil || *asked != 1 {
		t.Fatalf("looked %d times", *asked)
	}
}

func TestNobodyIsBorrowedFromWhileConnected(t *testing.T) {
	asked := lent(t, Logins{"firefox": {"b", "p"}}, 3)
	asking(t, func(Server) bool { return true })
	withLive(t, &fakeWay{})
	if HelperWay(context.Background()) != nil || *asked != 0 {
		t.Fatal("a helper beside a connection")
	}
}

// carried makes the held exit's connections land on a local server.
func carried(t *testing.T, to string) *int {
	n := 0
	was := borrowedOpen
	borrowedOpen = func(_ *Exit, target string, timeout time.Duration) (c net.Conn, spare []byte, err error) {
		n++
		return (&fakeWay{to: to}).Open(target, timeout)
	}
	t.Cleanup(func() { borrowedOpen = was })
	return &n
}

// A line that cuts the provider off: the question goes out by the helper, and
// the next one does not wait for the line again.
func TestFetchBorrowsAnExitWhenTheLineRefuses(t *testing.T) {
	lent(t, Logins{"firefox": {"b", "p"}}, 3)
	asking(t, func(Server) bool { return true })
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { w.Write([]byte(`{"ok":1}`)) }))
	defer api.Close()
	n := carried(t, strings.TrimPrefix(api.URL, "http://"))
	withResolvers(t)
	for i := 1; i <= 2; i++ {
		ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
		status, _, err := Fetch(ctx, "api.invalid", "http://api.invalid/x", "GET", nil, nil, 20*time.Second)
		cancel()
		if err != nil || status != 200 {
			t.Fatalf("%d, %v", status, err)
		}
		if *n != i {
			t.Fatalf("the helper carried %d of %d", *n, i)
		}
	}
	if !lineDead.Is("api.invalid") {
		t.Fatal("the line would be waited for again")
	}
	SetLive(nil)
	if lineDead.Is("api.invalid") {
		t.Fatal("still held against the line after the connection changed")
	}
}

// A line that works is never helped.
func TestFetchLeavesTheHelperAloneOnALineThatWorks(t *testing.T) {
	asked := lent(t, Logins{"firefox": {"b", "p"}}, 3)
	asking(t, func(Server) bool { return true })
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { w.Write([]byte(`[]`)) }))
	defer api.Close()
	if _, _, err := Fetch(context.Background(), "127.0.0.1", api.URL, "GET", nil, nil, 5*time.Second); err != nil {
		t.Fatal(err)
	}
	if *asked != 0 {
		t.Fatal("the accounts were asked for")
	}
}

// Firefox's pass is what the helper asks for itself: it must not wait for one.
func TestFirefoxsPassIsNotAskedForByWayOfItself(t *testing.T) {
	asked := lent(t, Logins{"firefox": {"b", "p"}}, 3)
	asking(t, func(Server) bool { return true })
	withResolvers(t)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	next := Routes(ctx, fxGuardHost, time.Second)
	for r, ok := next(); ok; r, ok = next() {
		if r.How == "helper" {
			t.Fatal("asked for by way of the helper")
		}
	}
	if *asked != 0 {
		t.Fatal("the accounts were asked for")
	}
}

// With nobody to borrow from, what is said is what the line said.
func TestFetchSaysWhatTheLineSaidWithoutAHelper(t *testing.T) {
	lent(t, Logins{}, 0)
	withResolvers(t)
	_, _, err := Fetch(context.Background(), "api.invalid", "http://api.invalid/x", "GET", nil, nil, 5*time.Second)
	if err == nil || errors.Is(err, ErrNoHelper) {
		t.Fatalf("said %v", err)
	}
}
