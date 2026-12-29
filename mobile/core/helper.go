package core

import (
	"context"
	"crypto/tls"
	"errors"
	"net"
	"sort"
	"sync"
	"sync/atomic"
	"time"
)

// A way out for this app's own questions, with nothing connected.
//
// A provider's API, a DNS-over-HTTPS resolver and a sign-in page can all be
// dead on a line whose exits are not: the exits are dialled at pinned
// addresses and take no name in the clear. Such a phone used to be told to
// connect first. But an exit is only a proxy asked for one connection at a
// time (Exit.Open), and needs no tunnel for that, so one belonging to an
// account that already works can carry the question by itself. The phone's
// other traffic goes on as it was.
//
// It is used only after the line itself has failed (Routes), and never while
// something is connected: then that is the way.

// helperOrder is whose exits are asked, in turn. Firefox VPN's first: it is
// the one a filtered line leaves alone. NordVPN's last, because a run of
// sign-ins is what makes it refuse an account for a while. Proton's are not
// here at all: its own login is one of the things this is for.
var helperOrder = []string{"firefox", "surfshark", "windscribe", "nordvpn"}

const (
	helperWidth = 3 // at once: more is what gets an account turned away
	helperEach  = 6 // of one provider's, before the next one's
	helperAsk   = 6 * time.Second
	helperFind  = 25 * time.Second
	helperKeep  = 5 * time.Minute // Firefox's pass outlives it by its margin
	helperRest  = 30 * time.Second
	helperShun  = 2 * time.Minute
)

// ErrNoHelper is no account here having an exit that can carry anything.
var ErrNoHelper = errors.New("no other account here could carry it")

type helperBook struct {
	mu    sync.Mutex
	exit  *Exit
	until time.Time
	none  time.Time // nothing was found; not looked for again before this
	shun  map[string]time.Time
	// finding is closed when the search under way ends; everybody wanting an
	// exit meanwhile waits for that one search.
	finding chan struct{}
}

var helper = &helperBook{shun: map[string]time.Time{}}

// helperLogins is where the app says what it can sign in with, asked for each
// search because Firefox's pass is good for minutes.
var helperLogins atomic.Pointer[func() Logins]

// SetHelper hands in the accounts that may be borrowed from; nil for none.
func SetHelper(ask func() Logins) {
	if ask == nil {
		helperLogins.Store(nil)
	} else {
		helperLogins.Store(&ask)
	}
	ForgetHelper()
}

// ForgetHelper drops the exit in use and what is known of the others: an
// account came or went, or the network is another one.
func ForgetHelper() {
	helper.mu.Lock()
	helper.exit, helper.none = nil, time.Time{}
	helper.shun = map[string]time.Time{}
	helper.mu.Unlock()
	lineDead.Clear()
}

// helperMay is whether it is worth asking at all. Cheap: it looks for nothing.
func helperMay() bool {
	if LiveWay() != nil || helperLogins.Load() == nil {
		return false
	}
	helper.mu.Lock()
	defer helper.mu.Unlock()
	return time.Now().After(helper.none)
}

// HelperWay is an exit that carries, found now if none is held, or nil.
func HelperWay(ctx context.Context) Way {
	if !helperMay() {
		return nil
	}
	if helper.get(ctx) == nil {
		return nil
	}
	return borrowed{}
}

// borrowed is whichever exit the book holds at the time of each connection.
type borrowed struct{}

func (borrowed) Open(target string, timeout time.Duration) (net.Conn, []byte, error) {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	var last error
	for range 2 {
		e := helper.get(ctx)
		if e == nil {
			break
		}
		conn, spare, err := borrowedOpen(e, target, timeout)
		if err == nil {
			return conn, spare, nil
		}
		last = err
		// It answered, and said no to the target: another exit would too.
		if errors.Is(err, ErrTargetRefused) {
			return nil, nil, err
		}
		helper.drop(e)
	}
	if last == nil {
		last = ErrNoHelper
	}
	return nil, nil, last
}

// borrowedOpen is Exit.Open, as a variable so a test needs no exits.
var borrowedOpen = (*Exit).Open

func (b *helperBook) drop(e *Exit) {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.shun[e.Addr] = time.Now().Add(helperShun)
	if b.exit == e {
		b.exit = nil
	}
}

func (b *helperBook) get(ctx context.Context) *Exit {
	b.mu.Lock()
	now := time.Now()
	if b.exit != nil && now.Before(b.until) {
		defer b.mu.Unlock()
		return b.exit
	}
	if now.Before(b.none) {
		b.mu.Unlock()
		return nil
	}
	if b.finding == nil {
		b.finding = make(chan struct{})
		go b.find(b.finding)
	}
	wait := b.finding
	b.mu.Unlock()
	select {
	case <-wait:
	case <-ctx.Done():
		return nil
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.exit
}

func (b *helperBook) find(done chan struct{}) {
	var got *Exit
	defer func() {
		b.mu.Lock()
		b.exit, b.until = got, time.Now().Add(helperKeep)
		if got == nil {
			b.none = time.Now().Add(helperRest)
		}
		b.finding = nil
		b.mu.Unlock()
		close(done)
	}()
	ask := helperLogins.Load()
	if ask == nil {
		return
	}
	logins := (*ask)()
	if len(logins) == 0 {
		return
	}
	cat, err := Scan(PinnedDir())
	if err != nil {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), helperFind)
	defer cancel()
	reach := loadReachAt(ReachHerePath())
	for _, provider := range helperOrder {
		login, ok := logins[provider]
		if !ok || login.User == "" || login.Password == "" {
			continue
		}
		if got = helperRace(ctx, b.candidates(cat.all, provider, logins, reach), login); got != nil {
			return
		}
	}
}

// candidates is a few of one provider's exits: what answered this line last,
// fastest first, then the ones nobody has asked, spread over the list. One
// that did not answer last time comes after those.
func (b *helperBook) candidates(all []Server, provider string, logins Logins, reach map[string]ReachRec) []Server {
	b.mu.Lock()
	defer b.mu.Unlock()
	now := time.Now()
	var good, unknown, bad []Server
	for _, s := range all {
		if exitProviderOf(s) != provider || s.Name == "" || now.Before(b.shun[s.Addr]) {
			continue
		}
		r, asked := reach[BaseName(s.File)]
		switch {
		case asked && r.Answered() && r.Ms != nil:
			good = append(good, s)
		case asked && r.OK != nil && !*r.OK:
			bad = append(bad, s)
		default:
			unknown = append(unknown, s)
		}
	}
	sort.SliceStable(good, func(i, j int) bool {
		return *reach[BaseName(good[i].File)].Ms < *reach[BaseName(good[j].File)].Ms
	})
	pick := append(good, spread(unknown, helperEach)...)
	pick, _ = resting.awake(append(pick, spread(bad, helperEach)...), logins)
	if len(pick) > helperEach {
		pick = pick[:helperEach]
	}
	return pick
}

// spread is n of a list taken evenly along it, or all of a shorter one: the
// first few of an alphabetical list are one country's.
func spread(from []Server, n int) []Server {
	if len(from) <= n {
		return from
	}
	out := make([]Server, 0, n)
	for i := range n {
		out = append(out, from[i*len(from)/n])
	}
	return out
}

// helperRace asks helperWidth exits at a time and answers with the first that
// takes the account. Apart from Race on purpose: that one keeps the failure
// report the window shows, and this is not a connect anybody asked for.
func helperRace(ctx context.Context, from []Server, login Login) *Exit {
	if len(from) == 0 {
		return nil
	}
	ctx, stop := context.WithCancel(ctx)
	defer stop()
	won := make(chan *Exit, len(from))
	feed := make(chan Server, len(from))
	for _, s := range from {
		feed <- s
	}
	close(feed)
	var wg sync.WaitGroup
	for range min(helperWidth, len(from)) {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for s := range feed {
				if ctx.Err() != nil {
					return
				}
				if _, err := helperTry(s, login, helperAsk); err != nil {
					continue
				}
				e := NewExit(s.Addr, s.Name, login.User, login.Password)
				e.Port = s.ProxyPort()
				won <- e
				return
			}
		}()
	}
	all := make(chan struct{})
	go func() { wg.Wait(); close(all) }()
	select {
	case e := <-won:
		return e
	case <-all:
		select {
		case e := <-won:
			return e
		default:
			return nil
		}
	case <-ctx.Done():
		return nil
	}
}

// helperTry is AskExit, as a variable so a test needs no exits.
var helperTry = AskExit

// -- what the line itself is good for ---------------------------------------------

// lineDead remembers which hosts the line refused and a helper reached, so
// that a sign-in asking every few seconds does not wait for the line each time.
var lineDead deadHosts

type deadHosts struct {
	mu sync.Mutex
	at map[string]time.Time
}

const lineDeadFor = 3 * time.Minute

func (d *deadHosts) Mark(host string) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.at == nil {
		d.at = map[string]time.Time{}
	}
	d.at[host] = time.Now()
}

func (d *deadHosts) Is(host string) bool {
	d.mu.Lock()
	defer d.mu.Unlock()
	return time.Since(d.at[host]) < lineDeadFor
}

func (d *deadHosts) Clear() {
	d.mu.Lock()
	d.at = nil
	d.mu.Unlock()
}

// LineReaches is whether every one of these hosts completes a handshake on
// the line as it is: whether a sign-in page needs any help at all.
func LineReaches(ctx context.Context, hosts []string, timeout time.Duration) bool {
	ctx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	answers := make(chan error, len(hosts))
	for _, host := range hosts {
		go func() {
			d := tls.Dialer{NetDialer: &net.Dialer{Control: dialControl}, Config: &tls.Config{ServerName: host}}
			c, err := d.DialContext(ctx, "tcp4", net.JoinHostPort(host, "443"))
			if err == nil {
				c.Close()
			}
			answers <- err
		}()
	}
	for range hosts {
		if <-answers != nil {
			return false
		}
	}
	return true
}

// NewHelperPage is the backend of a page proxy while nothing is connected:
// everything a sign-in window asks for leaves by a borrowed exit. Nil when no
// account here has one that answers.
func NewHelperPage(ctx context.Context) LANBackend {
	if w := HelperWay(ctx); w != nil {
		return wayBackend{w}
	}
	return nil
}
