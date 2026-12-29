package core

import (
	"bytes"
	"compress/gzip"
	"context"
	_ "embed"
	"encoding/json"
	"errors"
	"io"
	"net/netip"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"
)

// Every server the providers publish, with its address, kept in this project.
//
// Getting a provider's servers takes two things a filtered line refuses: the
// provider's own API, and an honest resolver for the names in its list. On
// 2026-12-26 a line in Iran answered neither for Surfshark, NordVPN or any
// DNS-over-HTTPS resolver this app knows, so the first servers could only be
// had with some other VPN already on. The lists themselves are public, and so
// are the addresses: cmd/fleet writes both down where they can be asked, the
// app carries one copy, and a newer one is read from this project's own
// repository, which such a line does answer.
//
// Nothing here is trusted with a password. A name has to be one of the
// provider's own (validate), and an exit still proves that name with its
// certificate before a login is sent, so a wrong or stale address is a server
// that does not connect and no more than that.
//
// Proton is not in it: its list is given to an account, not published.

// FleetVersion is the shape below. A list of another one is not read.
const FleetVersion = 1

// Fleet is the list as it is written down.
type Fleet struct {
	V          int           `json:"v"`
	At         int64         `json:"at"`
	Surfshark  []FleetSs     `json:"surfshark"`
	Windscribe []FleetWs     `json:"windscribe"`
	Nord       []FleetNord   `json:"nordvpn"`
	Firefox    []FleetFxAddr `json:"firefox"`
}

type FleetSs struct {
	Host    string   `json:"h"`
	Place   string   `json:"p,omitempty"`
	Country string   `json:"c,omitempty"`
	Load    int      `json:"l,omitempty"`
	IPs     []string `json:"ip"`
}

// FleetWs is one Windscribe exit. Free is which of its two lists it is in:
// they share no machine.
type FleetWs struct {
	Host    string `json:"h"`
	Country string `json:"cc"`
	City    string `json:"ct"`
	Code    string `json:"k"`
	Nick    string `json:"n,omitempty"`
	Load    *int   `json:"l,omitempty"`
	Gbps    int    `json:"g,omitempty"`
	P2P     bool   `json:"p2p,omitempty"`
	Premium bool   `json:"pm,omitempty"`
	Free    bool   `json:"f,omitempty"`
	IP      string `json:"ip"`
}

type FleetNord struct {
	Host    string `json:"h"`
	Country string `json:"cc"`
	City    string `json:"ct"`
	Name    string `json:"cn"`
	Load    *int   `json:"l,omitempty"`
	IP      string `json:"ip"`
}

// FleetFxAddr is where one of Mozilla's servers was. Its list is Mozilla's
// to give, and Mozilla answers; only the address needs a resolver.
type FleetFxAddr struct {
	Host string `json:"h"`
	IP   string `json:"ip"`
}

// windscribeExit is what Windscribe's own exits are called.
var windscribeExit = regexp.MustCompile(`^[a-z]{2}(?:-[a-z]+)*-\d{1,4}\.totallyacdn\.com$`)

func publicIPv4(s string) bool {
	ip, err := netip.ParseAddr(s)
	return err == nil && ip.Is4() && IsPublic(ip)
}

var cityCodeLike = regexp.MustCompile(`^[a-z0-9]{3}$`)

// validate leaves only rows that can be what they say: the name one of that
// provider's own, the address a public one, and what goes into a file name
// nothing but letters. Whoever could change the list could otherwise name a
// server of theirs, whose certificate would be perfectly good for its name.
func (f *Fleet) validate() {
	var ss []FleetSs
	for _, r := range f.Surfshark {
		if !surfsharkName.MatchString(r.Host) {
			continue
		}
		var ips []string
		for _, ip := range r.IPs {
			if publicIPv4(ip) {
				ips = append(ips, ip)
			}
		}
		if r.IPs = ips; len(ips) > 0 {
			ss = append(ss, r)
		}
	}
	f.Surfshark = ss

	var ws []FleetWs
	for _, r := range f.Windscribe {
		if windscribeExit.MatchString(r.Host) && twoLetters.MatchString(r.Country) &&
			cityCodeLike.MatchString(r.Code) && publicIPv4(r.IP) {
			ws = append(ws, r)
		}
	}
	f.Windscribe = ws

	var nv []FleetNord
	for _, r := range f.Nord {
		if nordHostname.MatchString(r.Host) && twoLetters.MatchString(r.Country) &&
			r.City != "" && publicIPv4(r.IP) {
			nv = append(nv, r)
		}
	}
	f.Nord = nv

	var fx []FleetFxAddr
	for _, r := range f.Firefox {
		if strings.HasSuffix(r.Host, fastlySuffix) && publicIPv4(r.IP) {
			fx = append(fx, r)
		}
	}
	f.Firefox = fx
}

// ReadFleet is a list out of its file, plain or gzipped, with nothing in it
// that validate would not pass.
func ReadFleet(b []byte) (*Fleet, error) {
	if len(b) > 2 && b[0] == 0x1f && b[1] == 0x8b {
		z, err := gzip.NewReader(bytes.NewReader(b))
		if err != nil {
			return nil, err
		}
		if b, err = io.ReadAll(io.LimitReader(z, 32<<20)); err != nil {
			return nil, err
		}
	}
	var f Fleet
	if err := json.Unmarshal(b, &f); err != nil {
		return nil, errors.New("the server list did not parse")
	}
	if f.V != FleetVersion {
		return nil, errors.New("the server list is of another version")
	}
	f.validate()
	if len(f.Surfshark)+len(f.Windscribe)+len(f.Nord) == 0 {
		return nil, errors.New("the server list is empty")
	}
	return &f, nil
}

// -- the copy in use ----------------------------------------------------------

//go:embed fleet/fleet.json.gz
var fleetCarried []byte

// Where a newer list is. Two hosts on two networks, for when one of them is
// the one that is blocked.
var fleetURLs = [][2]string{
	{"raw.githubusercontent.com", "https://raw.githubusercontent.com/sabi-karami/SABI-VPN/fleet/fleet.json"},
	{"cdn.jsdelivr.net", "https://cdn.jsdelivr.net/gh/sabi-karami/SABI-VPN@fleet/fleet.json"},
}

const (
	// A list this old is worth asking for again, and one asked for in vain is
	// left for a while: every caller would otherwise wait for the same dead line.
	fleetFresh = 12 * time.Hour
	fleetRest  = 5 * time.Minute
	fleetWait  = 12 * time.Second
)

var fleetBook struct {
	sync.Mutex
	held  *Fleet
	where string // the StateDir held was read for
	asked time.Time
}

// fleetFetch is Fetch, as a variable so a test can be GitHub.
var fleetFetch = Fetch

func fleetPath() string { return filepath.Join(StateDir(), "fleet.json") }

// CurrentFleet is the newest list there is: the one the app carries, the one
// last read from the repository, or a newer one from there now if the line
// lets it. It waits fleetWait at most, and always answers with something.
func CurrentFleet() *Fleet {
	fleetBook.Lock()
	defer fleetBook.Unlock()
	if fleetBook.held == nil || fleetBook.where != StateDir() {
		fleetBook.where, fleetBook.asked = StateDir(), time.Time{}
		fleetBook.held, _ = ReadFleet(fleetCarried)
		if fleetBook.held == nil {
			fleetBook.held = &Fleet{V: FleetVersion}
		}
		if b, err := os.ReadFile(fleetPath()); err == nil {
			if f, err := ReadFleet(b); err == nil && f.At > fleetBook.held.At {
				fleetBook.held = f
			}
		}
	}
	if time.Since(time.Unix(fleetBook.held.At, 0)) > fleetFresh && time.Since(fleetBook.asked) > fleetRest {
		fleetBook.asked = time.Now()
		if f := newerFleet(fleetBook.held.At); f != nil {
			fleetBook.held = f
			_ = writeJSON(fleetPath(), f)
		}
	}
	return fleetBook.held
}

// newerFleet asks both places at once and takes the first list newer than
// the one held, or nil.
func newerFleet(than int64) *Fleet {
	ctx, cancel := context.WithTimeout(context.Background(), fleetWait)
	defer cancel()
	got := make(chan *Fleet, len(fleetURLs))
	for _, u := range fleetURLs {
		go func(host, url string) {
			status, body, err := fleetFetch(ctx, host, url, "GET", nil, nil, fleetWait)
			if err != nil || status != 200 {
				got <- nil
				return
			}
			f, _ := ReadFleet(body)
			got <- f
		}(u[0], u[1])
	}
	for range fleetURLs {
		select {
		case f := <-got:
			if f != nil && f.At > than {
				return f
			}
		case <-ctx.Done():
			return nil
		}
	}
	return nil
}

// -- what each provider's own code takes from it --------------------------------

func (f *Fleet) surfshark() []SurfsharkServer {
	out := make([]SurfsharkServer, 0, len(f.Surfshark))
	for _, r := range f.Surfshark {
		out = append(out, SurfsharkServer{Hostname: r.Host, Country: r.Host[:2], Code: r.Host[3:6],
			Place: r.Place, CountryName: r.Country, Load: r.Load})
	}
	return out
}

func (f *Fleet) windscribe(premium bool) []WindscribeServer {
	var out []WindscribeServer
	for _, r := range f.Windscribe {
		if r.Free == premium {
			continue
		}
		out = append(out, WindscribeServer{Country: r.Country, City: r.City, Code: r.Code, Hostname: r.Host,
			Nick: r.Nick, Load: r.Load, Gbps: r.Gbps, P2P: r.P2P, Premium: r.Premium})
	}
	return out
}

func (f *Fleet) nord() []NordServer {
	out := make([]NordServer, 0, len(f.Nord))
	for _, r := range f.Nord {
		m := nordHostname.FindStringSubmatch(r.Host)
		out = append(out, NordServer{Country: r.Country, City: r.City, CountryName: r.Name,
			Hostname: r.Host, ProxyHost: m[1] + "." + nordDomain, IP: r.IP, Load: r.Load})
	}
	return out
}

// addresses is where a server was when the list was made, or nothing.
func (f *Fleet) addresses(host string) []string {
	host = strings.ToLower(host)
	for _, r := range f.Surfshark {
		if r.Host == host {
			return r.IPs
		}
	}
	for _, r := range f.Windscribe {
		if r.Host == host {
			return []string{r.IP}
		}
	}
	for _, r := range f.Firefox {
		if r.Host == host {
			return []string{r.IP}
		}
	}
	return nil
}

// -- making it -------------------------------------------------------------------

// fleetAddresses is how many a Surfshark name is written down with: as many
// as the app can be set to keep.
const fleetAddresses = 10

// MakeFleet asks every provider for its list and every name for its address.
// What a provider did not give is taken from was, so that one bad morning at
// one of them does not empty the list; why says which. For cmd/fleet, on a
// line that filters nothing.
func MakeFleet(ctx context.Context, was *Fleet, timeout time.Duration) (f *Fleet, why []string) {
	if was == nil {
		was = &Fleet{}
	}
	f = &Fleet{V: FleetVersion, At: time.Now().Unix()}
	keep := func(name string, got, had int, err error) bool {
		if err == nil && got*10 >= had*6 && got > 0 {
			return false
		}
		if err == nil {
			err = errors.New("the list came back much shorter than the last one")
		}
		why = append(why, name+": "+err.Error())
		return true
	}

	ss, err := SurfsharkServers(ctx, timeout)
	rows := make([]FleetSs, len(ss))
	lookAll(ctx, len(ss), func(ctx context.Context, i int) {
		s := ss[i]
		rows[i] = FleetSs{Host: s.Hostname, Place: s.Place, Country: s.CountryName, Load: s.Load,
			IPs: lookUp(ctx, s.Hostname, fleetAddresses)}
	})
	f.Surfshark = rows

	var free int
	var wsErr error
	for _, premium := range []bool{true, false} {
		list, err := WindscribeServers(ctx, timeout, premium)
		if err != nil {
			wsErr = err
		}
		part := make([]FleetWs, len(list))
		lookAll(ctx, len(list), func(ctx context.Context, i int) {
			s := list[i]
			part[i] = FleetWs{Host: s.Hostname, Country: s.Country, City: s.City, Code: s.Code, Nick: s.Nick,
				Load: s.Load, Gbps: s.Gbps, P2P: s.P2P, Premium: s.Premium, Free: !premium}
			if got := lookUp(ctx, s.Hostname, 1); len(got) > 0 {
				part[i].IP = got[0]
			}
		})
		if !premium {
			free = len(part)
		}
		f.Windscribe = append(f.Windscribe, part...)
	}
	if wsErr == nil && free == 0 {
		wsErr = errors.New("no free servers")
	}

	nv, nvErr := NordServers(ctx, timeout, 0)
	for _, s := range nv {
		f.Nord = append(f.Nord, FleetNord{Host: s.Hostname, Country: s.Country, City: s.City,
			Name: s.CountryName, Load: s.Load, IP: s.IP})
	}

	fx, fxErr := FirefoxServers(ctx, timeout)
	fxRows := make([]FleetFxAddr, len(fx))
	lookAll(ctx, len(fx), func(ctx context.Context, i int) {
		fxRows[i].Host = fx[i].Host
		if got := lookUp(ctx, fx[i].Host, 1); len(got) > 0 {
			fxRows[i].IP = got[0]
		}
	})
	f.Firefox = fxRows

	f.validate()
	if keep("Surfshark", len(f.Surfshark), len(was.Surfshark), err) {
		f.Surfshark = was.Surfshark
	}
	if keep("Windscribe", len(f.Windscribe), len(was.Windscribe), wsErr) {
		f.Windscribe = was.Windscribe
	}
	if keep("NordVPN", len(f.Nord), len(was.Nord), nvErr) {
		f.Nord = was.Nord
	}
	if keep("Firefox VPN", len(f.Firefox), len(was.Firefox), fxErr) {
		f.Firefox = was.Firefox
	}
	// In one order every time, so that a day on which nothing moved changes
	// little in the repository.
	sort.Slice(f.Surfshark, func(i, j int) bool { return f.Surfshark[i].Host < f.Surfshark[j].Host })
	sort.Slice(f.Windscribe, func(i, j int) bool {
		a, b := f.Windscribe[i], f.Windscribe[j]
		if a.Free != b.Free {
			return b.Free
		}
		return a.Host < b.Host
	})
	sort.Slice(f.Nord, func(i, j int) bool { return f.Nord[i].Host < f.Nord[j].Host })
	sort.Slice(f.Firefox, func(i, j int) bool { return f.Firefox[i].Host < f.Firefox[j].Host })
	return f, why
}

// lookAll runs one lookup per row, pinWidth at a time.
func lookAll(ctx context.Context, n int, one func(context.Context, int)) {
	gate := make(chan struct{}, pinWidth)
	var wg sync.WaitGroup
	for i := range n {
		wg.Add(1)
		gate <- struct{}{}
		go func() {
			defer wg.Done()
			defer func() { <-gate }()
			one(ctx, i)
		}()
	}
	wg.Wait()
}

func lookUp(ctx context.Context, host string, want int) []string {
	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	got, err := ResolveWide(ctx, nil, PinSources, host, want)
	if err != nil {
		return nil
	}
	out := make([]string, 0, want)
	for _, a := range got {
		if a.Is4() && len(out) < want {
			out = append(out, a.String())
		}
	}
	sort.Strings(out)
	return out
}
