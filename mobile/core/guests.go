package core

import (
	"net"
	"sort"
	"strings"
	"sync"
	"time"
)

// Which devices on the network may use the shared connection.
//
// The first time a device calls, its connections are held while the phone's
// owner is asked about it. Held rather than refused, so that the page it
// asked for opens by itself once it is let in. There used to be a password
// instead, and Android's Wi-Fi settings have nowhere to put one.
//
// A device is known by its address here together with this phone's own
// address on that network. Android keeps the hardware addresses to itself,
// and 192.168.1.5 at home is not 192.168.1.5 in a café, where this phone's
// own address is another one too. For the same reason nothing is written
// down: the answers last until sharing is turned off or the app ends.
//
// The desktop does the same (Guests in core/ovpn-proxy.py).

const (
	guestWait     = 60 * time.Second // how long one connection is held
	guestLinger   = 90 * time.Second // how long one that stopped trying is still asked about
	guestHeldEach = 12               // connections held for one device: the newest
	guestHeldAll  = 64
	guestAskMax   = 8 // devices asked about at once
	guestMax      = 64
)

// Guest is one device, as the screen shows it.
type Guest struct {
	ID   string `json:"id"`
	IP   string `json:"ip"`
	Kind string `json:"kind"`
	OK   bool   `json:"ok"`
	Now  bool   `json:"now"` // has a connection open
}

type guestAsk struct {
	Guest
	at, seen time.Time
}

type guestSpot struct {
	id  string
	out chan struct{} // closed when a newer connection takes its place
}

// Guests holds the answers. The zero value lets nobody in.
type Guests struct {
	mu      sync.Mutex
	known   map[string]*Guest
	asking  map[string]*guestAsk
	held    []*guestSpot
	live    map[net.Conn]string
	changed chan struct{} // closed and replaced at every answer
	now     func() time.Time
	wait    time.Duration
}

func NewGuests() *Guests {
	return &Guests{
		known: map[string]*Guest{}, asking: map[string]*guestAsk{},
		live: map[net.Conn]string{}, changed: make(chan struct{}),
		now: time.Now, wait: guestWait,
	}
}

// guestID is what a connection's device is known by.
func guestID(c net.Conn) string {
	own, _, _ := net.SplitHostPort(c.LocalAddr().String())
	ip, _, _ := net.SplitHostPort(c.RemoteAddr().String())
	return own + "|" + ip
}

// Known is whether that connection's device has been let in already.
func (g *Guests) Known(c net.Conn) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	k := g.known[guestID(c)]
	return k != nil && k.OK
}

// Admit waits for the answer about c's device and says whether it may go on.
// stop ends the wait: the proxy is closing.
func (g *Guests) Admit(c net.Conn, kind string, stop <-chan struct{}) bool {
	id := guestID(c)
	_, ip, _ := strings.Cut(id, "|")
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.known[id] == nil {
		if !g.ask(id, ip, kind) {
			return false
		}
		spot := &guestSpot{id: id, out: make(chan struct{})}
		mine, first := 0, -1
		for i, h := range g.held {
			if h.id == id {
				if first < 0 {
					first = i
				}
				mine++
			}
		}
		if mine >= guestHeldEach {
			close(g.held[first].out)
			g.held = append(g.held[:first], g.held[first+1:]...)
		} else if len(g.held) >= guestHeldAll {
			return false
		}
		g.held = append(g.held, spot)
		t := time.NewTimer(g.wait)
		defer t.Stop()
		for waiting := true; waiting && g.known[id] == nil; {
			ch := g.changed
			g.mu.Unlock()
			select {
			case <-ch:
			case <-spot.out:
				waiting = false
			case <-t.C:
				waiting = false
			case <-stop:
				waiting = false
			}
			g.mu.Lock()
		}
		for i, h := range g.held {
			if h == spot {
				g.held = append(g.held[:i], g.held[i+1:]...)
				break
			}
		}
	}
	k := g.known[id]
	if k == nil || !k.OK {
		return false
	}
	g.live[c] = id
	return true
}

func (g *Guests) ask(id, ip, kind string) bool {
	now := g.now()
	g.tidy(now)
	if a := g.asking[id]; a != nil {
		a.seen = now
		if a.Kind == "" {
			a.Kind = kind
		}
		return true
	}
	if len(g.asking) >= guestAskMax {
		return false
	}
	g.asking[id] = &guestAsk{Guest: Guest{ID: id, IP: ip, Kind: kind}, at: now, seen: now}
	return true
}

// tidy drops the devices that stopped trying before anybody answered.
func (g *Guests) tidy(now time.Time) {
	for id, a := range g.asking {
		waiting := false
		for _, h := range g.held {
			waiting = waiting || h.id == id
		}
		if !waiting && now.Sub(a.seen) > guestLinger {
			delete(g.asking, id)
		}
	}
}

// Gone forgets a connection that ended.
func (g *Guests) Gone(c net.Conn) {
	g.mu.Lock()
	delete(g.live, c)
	g.mu.Unlock()
}

// tell wakes everything that is held. Under the lock.
func (g *Guests) tell() {
	close(g.changed)
	g.changed = make(chan struct{})
}

// cut closes what a device that is not in has open. Under the lock; closing
// a socket does not wait for anything.
func (g *Guests) cut() {
	for c, id := range g.live {
		if k := g.known[id]; k == nil || !k.OK {
			c.Close()
			delete(g.live, c)
		}
	}
}

// Answer lets a device in or turns it away, at once. False when nobody by
// that id has asked.
func (g *Guests) Answer(id string, ok bool) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	k := g.known[id]
	if k == nil {
		a := g.asking[id]
		if a == nil || len(g.known) >= guestMax {
			return false
		}
		k = &Guest{ID: a.ID, IP: a.IP, Kind: a.Kind}
		g.known[id] = k
	}
	delete(g.asking, id)
	k.OK = ok
	g.cut()
	g.tell()
	return true
}

// Forget takes a device off the list: cut now, asked about if it comes back.
func (g *Guests) Forget(id string) {
	g.mu.Lock()
	delete(g.known, id)
	g.cut()
	g.mu.Unlock()
}

// Clear forgets everybody.
func (g *Guests) Clear() {
	g.mu.Lock()
	g.known = map[string]*Guest{}
	g.asking = map[string]*guestAsk{}
	g.cut()
	g.mu.Unlock()
}

// List is who has been answered about and who is waiting, longest first.
func (g *Guests) List() (guests, asking []Guest) {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.tidy(g.now())
	open := map[string]bool{}
	for _, id := range g.live {
		open[id] = true
	}
	guests, asking = []Guest{}, []Guest{}
	for _, k := range g.known {
		one := *k
		one.Now = open[k.ID]
		guests = append(guests, one)
	}
	sort.Slice(guests, func(i, j int) bool {
		if guests[i].OK != guests[j].OK {
			return guests[i].OK
		}
		return guests[i].ID < guests[j].ID
	})
	rows := make([]*guestAsk, 0, len(g.asking))
	for _, a := range g.asking {
		rows = append(rows, a)
	}
	sort.Slice(rows, func(i, j int) bool { return rows[i].at.Before(rows[j].at) })
	for _, a := range rows {
		asking = append(asking, a.Guest)
	}
	return guests, asking
}

// deviceKind is what a device says it is in its own request, and only ever
// one of these words: it is shown to somebody making up their mind, so
// nothing the device wrote is repeated.
func deviceKind(userAgent string) string {
	ua := strings.ToLower(userAgent)
	for _, k := range [][2]string{
		{"iphone", "iPhone"}, {"ipad", "iPad"}, {"android", "Android"},
		{"windows", "Windows"}, {"macintosh", "Mac"}, {"mac os x", "Mac"},
		{"darwin", "Apple"}, {"linux", "Linux"},
	} {
		if strings.Contains(ua, k[0]) {
			return k[1]
		}
	}
	return ""
}
