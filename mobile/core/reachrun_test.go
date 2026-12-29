package core

import (
	"errors"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// The two kinds of run, with the network answered for.
//
// A run of CheckTLS signs in to nothing and needs no account. A run of
// CheckLogin signs in only to exits that answer a handshake - the ones found
// alive lately are believed, the rest are asked first - and never more than
// LoginPerProvider of a provider at once.

type reachWorld struct {
	mu                   sync.Mutex
	handshakes, signedIn []string
	inflight, peak       int32
}

func (w *reachWorld) install(t *testing.T, dead map[string]bool, noPing map[string]bool) {
	t.Helper()
	oldAsk, oldTLS, oldPing := askOne, tlsCheck, ping1
	t.Cleanup(func() { askOne, tlsCheck, ping1 = oldAsk, oldTLS, oldPing })
	ping1 = func(s Server, _ time.Duration) error {
		if noPing[s.Addr] {
			return errors.New("no answer")
		}
		return nil
	}
	tlsCheck = func(s Server, _ time.Duration) (time.Duration, error) {
		w.mu.Lock()
		w.handshakes = append(w.handshakes, s.File)
		w.mu.Unlock()
		if dead[s.File] {
			return 0, errors.New("timed out")
		}
		return 20 * time.Millisecond, nil
	}
	askOne = func(s Server, _ Login, _ time.Duration) (time.Duration, error) {
		n := atomic.AddInt32(&w.inflight, 1)
		for {
			p := atomic.LoadInt32(&w.peak)
			if n <= p || atomic.CompareAndSwapInt32(&w.peak, p, n) {
				break
			}
		}
		time.Sleep(5 * time.Millisecond)
		atomic.AddInt32(&w.inflight, -1)
		w.mu.Lock()
		w.signedIn = append(w.signedIn, s.File)
		w.mu.Unlock()
		return 30 * time.Millisecond, nil
	}
}

func servers(provider string, n int) []Server {
	var out []Server
	for i := 0; i < n; i++ {
		name := provider + string(rune('a'+i))
		out = append(out, Server{Addr: "10.0.0." + string(rune('1'+i)), Name: name + ".example",
			File: name + ".ovpn", Provider: provider})
	}
	return out
}

func contains(list []string, s string) bool {
	for _, x := range list {
		if x == s {
			return true
		}
	}
	return false
}

func TestTLSRunSignsInToNothingAndNeedsNoAccount(t *testing.T) {
	SetDataDir(t.TempDir())
	EnsureDirs()
	pool := servers("surfshark", 4)
	w := &reachWorld{}
	w.install(t, map[string]bool{pool[2].File: true}, nil)

	reach := map[string]ReachRec{}
	tested, total, ok, _, _, err := TestReach(pool, Logins{}, reach, time.Second, 24,
		CheckTLS, nil, make(chan struct{}))
	if err != nil {
		t.Fatalf("a handshake run needs no credentials, got %v", err)
	}
	if len(w.signedIn) != 0 {
		t.Fatalf("signed in to %v", w.signedIn)
	}
	if total != 4 || tested != 4 || ok != 3 {
		t.Fatalf("tested %d of %d, %d alive", tested, total, ok)
	}
	if r := reach[pool[0].File]; r.Check != CheckTLS || !r.Answered() {
		t.Fatalf("record %+v", r)
	}
	if r := reach[pool[2].File]; r.Answered() || r.Why == "" {
		t.Fatalf("the dead one: %+v", r)
	}
}

func TestLoginRunSignsInOnlyToWhatIsAlive(t *testing.T) {
	SetDataDir(t.TempDir())
	EnsureDirs()
	pool := servers("surfshark", 5)
	w := &reachWorld{}
	// 0: found alive a minute ago, so believed. 1,2: never tested, 2 is dead.
	// 3: found dead a day ago and answers now. 4: answers nothing at all.
	w.install(t, map[string]bool{pool[2].File: true}, map[string]bool{pool[4].Addr: true})
	yes := true
	reach := map[string]ReachRec{
		pool[0].File: {OK: &yes, At: time.Now().Unix() - 60, Check: CheckTLS},
	}
	logins := Logins{"surfshark": {User: "u", Password: "p"}}

	_, total, ok, _, _, err := TestReach(pool, logins, reach, time.Second, 24,
		CheckLogin, nil, make(chan struct{}))
	if err != nil {
		t.Fatal(err)
	}
	if total != 5 {
		t.Fatalf("total %d", total)
	}
	if contains(w.handshakes, pool[0].File) {
		t.Fatal("the one found alive a minute ago was asked again")
	}
	for _, i := range []int{1, 2, 3} {
		if !contains(w.handshakes, pool[i].File) {
			t.Fatalf("exit %d was never handshaken", i)
		}
	}
	if contains(w.handshakes, pool[4].File) || contains(w.signedIn, pool[4].File) {
		t.Fatal("the one that never answered a ping was asked something")
	}
	if contains(w.signedIn, pool[2].File) {
		t.Fatal("signed in to a dead exit")
	}
	for _, i := range []int{0, 1, 3} {
		if !contains(w.signedIn, pool[i].File) {
			t.Fatalf("exit %d was alive and not signed in to: %v", i, w.signedIn)
		}
	}
	if ok != 3 {
		t.Fatalf("%d took the account", ok)
	}
	if r := reach[pool[1].File]; r.Check != CheckLogin {
		t.Fatalf("record %+v", r)
	}
}

func TestLoginRunNeedsAnAccountAndNeverMoreThanFourAtOnce(t *testing.T) {
	SetDataDir(t.TempDir())
	EnsureDirs()
	pool := servers("windscribe", 8)

	w := &reachWorld{}
	w.install(t, nil, nil)
	if _, _, _, _, _, err := TestReach(pool, Logins{}, map[string]ReachRec{}, time.Second, 24,
		CheckLogin, nil, make(chan struct{})); err == nil {
		t.Fatal("a login run with no account should refuse")
	}

	logins := Logins{"windscribe": {User: "u", Password: "p"}}
	if _, _, _, _, _, err := TestReach(pool, logins, map[string]ReachRec{}, time.Second, 24,
		CheckLogin, nil, make(chan struct{})); err != nil {
		t.Fatal(err)
	}
	if w.peak > LoginPerProvider {
		t.Fatalf("%d sign-ins at once to one provider", w.peak)
	}
	if len(w.signedIn) != 8 {
		t.Fatalf("signed in to %d of 8", len(w.signedIn))
	}
}

type hears func(string)

func (h hears) OnReach(p string) { h(p) }

// A run stopped part way keeps every time it got, so the list can be put in
// order by them - and calls nothing dead that it asked only once.
func TestAStoppedRunKeepsTheTimesItGot(t *testing.T) {
	SetDataDir(t.TempDir())
	EnsureDirs()
	pool := servers("surfshark", 5)
	w := &reachWorld{}
	w.install(t, nil, map[string]bool{pool[3].Addr: true, pool[4].Addr: true})

	yes, no, old := true, false, 900
	at := time.Now().Unix() - 90
	reach := map[string]ReachRec{
		// 1 shook hands before, 2 answered a ping and then failed, 3 was
		// alive and misses this one ping. 0 and 4 were never tried.
		pool[1].File: {OK: &yes, Ms: &old, At: at, Check: CheckTLS},
		pool[2].File: {OK: &no, Ms: &old, At: at, Why: "timed out"},
		pool[3].File: {OK: &yes, Ms: &old, At: at, Check: CheckTLS},
	}
	stop := make(chan struct{})
	var once sync.Once
	tested, total, ok, _, cancelled, err := TestReach(pool, Logins{}, reach, time.Second, 24,
		CheckTLS, hears(func(p string) {
			if strings.Contains(p, `"done":5`) {
				once.Do(func() { close(stop) })
			}
		}), stop)
	if err != nil {
		t.Fatal(err)
	}
	if !cancelled || tested != 5 || total != 5 || ok != 2 {
		t.Fatalf("cancelled %v, tested %d of %d, %d answered", cancelled, tested, total, ok)
	}
	if len(w.handshakes) != 0 {
		t.Fatalf("handshaken after the stop: %v", w.handshakes)
	}
	if r := reach[pool[0].File]; !r.Answered() || r.Check != CheckPing || r.Ms == nil {
		t.Fatalf("one that only answered a ping: %+v", r)
	}
	if r := reach[pool[1].File]; !r.Answered() || r.Check != CheckTLS || r.At != at || *r.Ms == old {
		t.Fatalf("one that shook hands before: %+v", r)
	}
	if r := reach[pool[2].File]; r.OK == nil || *r.OK {
		t.Fatalf("one that lately failed: %+v", r)
	}
	if r := reach[pool[3].File]; !r.Answered() || *r.Ms != old {
		t.Fatalf("one missed ping killed an exit: %+v", r)
	}
	if r, there := reach[pool[4].File]; there {
		t.Fatalf("one never tried, missed once: %+v", r)
	}
	if len(LoadReach()) != 4 {
		t.Fatalf("on disk: %v", LoadReach())
	}

	// A bolt after it still shakes hands before it signs in.
	logins := Logins{"surfshark": {User: "u", Password: "p"}}
	if _, _, _, _, _, err := TestReach(pool[:1], logins, reach, time.Second, 24,
		CheckLogin, nil, make(chan struct{})); err != nil {
		t.Fatal(err)
	}
	if !contains(w.handshakes, pool[0].File) {
		t.Fatal("a kept ping was taken for a handshake")
	}
}
