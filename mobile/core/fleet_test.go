package core

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

// atHome gives a test a data folder of its own, and a list nobody asked for yet.
func atHome(t *testing.T) string {
	t.Helper()
	was := DataDir()
	dir := t.TempDir()
	SetDataDir(dir)
	if err := EnsureDirs(); err != nil {
		t.Fatal(err)
	}
	fleetBook.Lock()
	fleetBook.held = nil
	fleetBook.Unlock()
	t.Cleanup(func() {
		SetDataDir(was)
		fleetBook.Lock()
		fleetBook.held = nil
		fleetBook.Unlock()
	})
	return dir
}

// github is what the repository answers, for one test.
func github(t *testing.T, answer func(url string) (int, []byte, error)) {
	was := fleetFetch
	fleetFetch = func(_ context.Context, _, url, _ string, _ map[string]string, _ []byte, _ time.Duration) (int, []byte, error) {
		return answer(url)
	}
	t.Cleanup(func() { fleetFetch = was })
}

func offline(string) (int, []byte, error) { return 0, nil, errors.New("no line") }

func aFleet(at int64) Fleet {
	load := 7
	return Fleet{V: FleetVersion, At: at,
		Surfshark: []FleetSs{{Host: "de-fra.prod.surfshark.com", Place: "Frankfurt", Country: "Germany",
			IPs: []string{"203.0.114.1", "203.0.114.2", "203.0.114.3"}}},
		Windscribe: []FleetWs{
			{Host: "us-east-051.totallyacdn.com", Country: "us", City: "Boston", Code: "bos", IP: "203.0.114.9"},
			{Host: "ca-west-029.totallyacdn.com", Country: "ca", City: "Vancouver", Code: "van", Free: true, IP: "203.0.114.10"}},
		Nord: []FleetNord{{Host: "de1665.nordvpn.com", Country: "de", City: "Berlin", Name: "Germany", Load: &load, IP: "203.0.114.20"}},
	}
}

func written(t *testing.T, f Fleet) []byte {
	t.Helper()
	b, err := json.Marshal(f)
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func TestTheListTheAppCarriesIsWhole(t *testing.T) {
	f, err := ReadFleet(fleetCarried)
	if err != nil {
		t.Fatal(err)
	}
	if len(f.Surfshark) < 100 || len(f.windscribe(true)) < 200 || len(f.windscribe(false)) < 30 ||
		len(f.Nord) < 2000 || len(f.Firefox) < 20 {
		t.Fatalf("Surfshark %d, Windscribe %d and %d free, NordVPN %d, Firefox %d", len(f.Surfshark),
			len(f.windscribe(true)), len(f.windscribe(false)), len(f.Nord), len(f.Firefox))
	}
}

// A list somebody else could write to must not be able to send a login to a
// server of theirs, nor write outside the folder.
func TestAListNamesOnlyTheProvidersOwnServers(t *testing.T) {
	f := aFleet(1)
	f.Surfshark = append(f.Surfshark,
		FleetSs{Host: "de-fra.prod.surfshark.com.evil.example", IPs: []string{"203.0.114.66"}},
		FleetSs{Host: "nl-ams.prod.surfshark.com", IPs: []string{"10.10.34.35", "192.168.1.1"}})
	f.Windscribe = append(f.Windscribe,
		FleetWs{Host: "de-001.evil.example", Country: "de", City: "x", Code: "xxx", IP: "203.0.114.66"},
		FleetWs{Host: "de-001.totallyacdn.com", Country: "../", City: "x", Code: "xxx", IP: "203.0.114.66"},
		FleetWs{Host: "de-001.totallyacdn.com", Country: "de", City: "x", Code: "../", IP: "203.0.114.66"})
	f.Nord = append(f.Nord, FleetNord{Host: "evil.example", Country: "de", City: "x", IP: "203.0.114.66"},
		FleetNord{Host: "de1.nordvpn.com", Country: "de", City: "x", IP: "127.0.0.1"})
	f.Firefox = []FleetFxAddr{{Host: "a.evil.example", IP: "203.0.114.66"}}
	got, err := ReadFleet(written(t, f))
	if err != nil {
		t.Fatal(err)
	}
	if len(got.Surfshark) != 1 || len(got.Windscribe) != 2 || len(got.Nord) != 1 || len(got.Firefox) != 0 {
		t.Fatalf("kept %+v", got)
	}
}

func TestANewerListIsTakenAndKept(t *testing.T) {
	atHome(t)
	newer := aFleet(time.Now().Unix())
	asked := 0
	github(t, func(url string) (int, []byte, error) {
		if strings.Contains(url, "jsdelivr") {
			return 0, nil, errors.New("blocked")
		}
		asked++
		return 200, written(t, newer), nil
	})
	// As if the one carried were months old.
	was := fleetCarried
	fleetCarried = written(t, aFleet(1000))
	t.Cleanup(func() { fleetCarried = was })

	if got := CurrentFleet(); got.At != newer.At {
		t.Fatalf("held the list of %d", got.At)
	}
	if CurrentFleet(); asked != 1 {
		t.Fatalf("asked %d times", asked)
	}
	// The next start has it without a line.
	fleetBook.Lock()
	fleetBook.held = nil
	fleetBook.Unlock()
	github(t, offline)
	if got := CurrentFleet(); got.At != newer.At {
		t.Fatalf("after a restart held the list of %d", got.At)
	}
}

func TestAnOlderOrBrokenListIsNotTaken(t *testing.T) {
	atHome(t)
	was := fleetCarried
	fleetCarried = written(t, aFleet(1000))
	t.Cleanup(func() { fleetCarried = was })
	for _, body := range []string{string(written(t, aFleet(900))), `{"v":2,"at":5000000000}`, `{"v":1,"at":5000000000}`, `<html>`} {
		fleetBook.Lock()
		fleetBook.held = nil
		fleetBook.Unlock()
		github(t, func(string) (int, []byte, error) { return 200, []byte(body), nil })
		if got := CurrentFleet(); got.At != 1000 || len(got.Surfshark) != 1 {
			t.Fatalf("%.20s: held %+v", body, got)
		}
	}
}

// The whole of what a phone on a filtered line needs: neither the provider
// nor any resolver answers, nobody else is signed in, and there are servers.
func TestServersArePinnedWithNothingAnswering(t *testing.T) {
	dir := atHome(t)
	github(t, offline)
	was := fleetCarried
	fleetCarried = written(t, aFleet(1000))
	oldR := Resolvers
	Resolvers = map[string][]string{"cloudflare": {"http://127.0.0.1:1/"}, "google": {"http://127.0.0.1:1/"}}
	t.Cleanup(func() { fleetCarried = was; Resolvers = oldR })
	SetLive(nil)

	gone, cancel := context.WithCancel(context.Background())
	cancel() // no provider's API answers
	if _, total, _, added, _, err := WriteSurfsharkConfigs(gone, ConfigsDir(), time.Second); err != nil || total != 1 || added != 1 {
		t.Fatalf("Surfshark: %d, %d, %v", total, added, err)
	}
	if _, n, _, _, _, err := WriteWindscribeConfigs(gone, WindscribeDir(), true, time.Second); err != nil || n != 1 {
		t.Fatalf("Windscribe free: %d, %v", n, err)
	}
	if _, n, _, _, _, _, err := WriteNordConfigs(gone, PinnedDir(), time.Second, 0); err != nil || n != 1 {
		t.Fatalf("NordVPN: %d, %v", n, err)
	}
	for inbox, ips := range map[string]int{ConfigsDir(): 2, WindscribeDir(): 1} {
		var said []string
		pinRun(PinOptions{Inbox: inbox, Out: PinnedDir(), Route: "direct", MaxIPs: ips},
			pinTold(func(s string) { said = append(said, s) }), make(chan struct{}))
		if last := said[len(said)-1]; !strings.Contains(last, `"finished"`) {
			t.Fatalf("ended with %s", last)
		}
	}
	names, _ := filepath.Glob(filepath.Join(dir, "pinned", "*.ovpn"))
	if len(names) != 4 {
		t.Fatalf("pinned %v", names)
	}
	cat, err := Scan(PinnedDir())
	if err != nil {
		t.Fatal(err)
	}
	by := map[string]Server{}
	for _, s := range cat.all {
		by[s.Provider+" "+s.Addr] = s
	}
	if by["surfshark 203.0.114.1"].Name != "de-fra.prod.surfshark.com" ||
		by["windscribe 203.0.114.10"].Name != "ca-west-029.totallyacdn.com" ||
		by["nordvpn 203.0.114.20"].Name != "de1665.proxy.nordvpn.com" {
		t.Fatalf("read back %+v", by)
	}
	if _, err := os.Stat(SurfsharkMetaPath()); err != nil {
		t.Fatal("the city names were not kept")
	}
}

// With only a borrowed exit to ask by, the list is taken at its word while it
// is new, and what is asked goes over a few connections that are kept.
func TestABorrowedExitIsAskedLittle(t *testing.T) {
	lent(t, Logins{"firefox": {"b", "p"}}, 1)
	asking(t, func(Server) bool { return true })
	github(t, offline)
	was, oldR := fleetCarried, Resolvers
	t.Cleanup(func() { fleetCarried, Resolvers = was, oldR })

	var mu sync.Mutex
	asked := map[string]int{}
	doh := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		asked[r.URL.Query().Get("name")]++
		mu.Unlock()
		fmt.Fprint(w, `{"Status":0,"Answer":[{"type":1,"data":"203.0.114.77"}]}`)
	}))
	defer doh.Close()
	// Behind the exit only: nothing listens there on the line.
	Resolvers = map[string][]string{"cloudflare": {"http://127.0.0.1:1/q"}}
	opened := carried(t, strings.TrimPrefix(doh.URL, "http://"))

	inbox := t.TempDir()
	put := func(host string) {
		if err := os.WriteFile(filepath.Join(inbox, host+"_tcp.ovpn"), []byte("client\nremote "+host+" 1443\n"), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	known := "de-fra.prod.surfshark.com"
	put(known)
	for i := range 20 {
		put(fmt.Sprintf("xx-n%02d.prod.surfshark.com", i))
	}
	for _, age := range []time.Duration{0, 2 * fleetTrusted} {
		fleetCarried = written(t, aFleet(time.Now().Add(-age).Unix()))
		fleetBook.Lock()
		fleetBook.held = nil
		fleetBook.Unlock()
		asked, *opened = map[string]int{}, 0
		out := t.TempDir()
		pinRun(PinOptions{Inbox: inbox, Out: out, Route: "direct", MaxIPs: 1}, nil, make(chan struct{}))
		if got := countOvpn(out); got != 21 {
			t.Fatalf("%v old: %d pinned", age, got)
		}
		// Once is the question that finds the resolver alive.
		if got := asked[known]; (got > 1) != (age > 0) {
			t.Fatalf("%v old: a listed name was asked about %d times", age, got)
		}
		if asked["xx-n07.prod.surfshark.com"] == 0 || *opened > 4 {
			t.Fatalf("%v old: %d names over %d connections", age, len(asked), *opened)
		}
	}
}

type pinTold func(string)

func (f pinTold) OnPin(s string) { f(s) }

// A resolver that says a name is gone is believed over the list.
func TestANameThatIsGoneIsNotPinnedFromTheList(t *testing.T) {
	atHome(t)
	github(t, offline)
	was := fleetCarried
	fleetCarried = written(t, aFleet(1000))
	t.Cleanup(func() { fleetCarried = was })
	d := &fakeDoh{}
	gone := func(string, string) (int, []string) { return 3, nil }
	swapResolvers(t, d.serve("cloudflare", gone), d.serve("google", gone))
	if err := os.WriteFile(filepath.Join(ConfigsDir(), "de-fra.prod.surfshark.com_tcp.ovpn"),
		[]byte("client\nremote de-fra.prod.surfshark.com 1443\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	pinRun(PinOptions{Inbox: ConfigsDir(), Out: PinnedDir(), Route: "direct", MaxIPs: 4}, nil, make(chan struct{}))
	if n := countOvpn(PinnedDir()); n != 0 {
		t.Fatalf("%d pinned", n)
	}
}
