package core

import (
	"crypto/sha256"
	"fmt"
	"sort"
	"strings"
	"sync"
	"time"
)

// Exits that turned the account away a moment ago, left alone for a while.
//
// NordVPN answers 407 to an account that worked a minute earlier, on any
// server, and stops by itself minutes later (app/nordvpn.py, REFUSAL_REST:
// under four minutes after the last refusal, measured 2026-12-25; why it
// does it is not known). Pressing Connect again meanwhile is one more
// refused sign-in, and too many of those is what gets an account refused
// everywhere. So the exit is not asked again until the time is up, and the
// window is told when that is.
//
// Held here rather than in a Client, because the phone makes a new Client
// for every connect.

// refusalRest is how long, for the providers whose refusals are known to
// pass. The others' are not waited out: one exit refusing there is ordinary
// and says nothing about the next minute.
var refusalRest = map[string]time.Duration{"nordvpn": 4 * time.Minute}

type restBook struct {
	mu sync.Mutex
	// Account, then the exit's file: when it refused.
	at map[string]map[string]time.Time
}

var resting = &restBook{at: map[string]map[string]time.Time{}}

// now is held where a test can move it.
var now = time.Now

func exitProviderOf(s Server) string {
	if s.Provider == "" {
		return "surfshark"
	}
	return s.Provider
}

// restKey is the account, not the provider: another account of the same one
// is asked straight away.
func restKey(provider string, l Login) string {
	sum := sha256.Sum256([]byte(l.User + "\n" + l.Password))
	return fmt.Sprintf("%s:%x", provider, sum[:8])
}

func exitKey(s Server) string {
	if s.File != "" {
		return s.File
	}
	return s.Addr
}

// refused writes down that these exits turned their account away just now.
func (b *restBook) refused(servers []Server, logins Logins) {
	b.mu.Lock()
	defer b.mu.Unlock()
	for _, s := range servers {
		p := exitProviderOf(s)
		login, ok := logins.For(s)
		if refusalRest[p] == 0 || !ok {
			continue
		}
		k := restKey(p, login)
		if b.at[k] == nil {
			b.at[k] = map[string]time.Time{}
		}
		b.at[k][exitKey(s)] = now()
	}
}

// accepted forgets an account's refusals: it has just been let in.
func (b *restBook) accepted(s Server, logins Logins) {
	if login, ok := logins.For(s); ok {
		b.mu.Lock()
		delete(b.at, restKey(exitProviderOf(s), login))
		b.mu.Unlock()
	}
}

// awake is the exits that may be asked, and when the first of the others may.
//
// One exit that refused is left alone by itself, so another can still be
// tried. Two that refused are the account rather than the exit, and then all
// of the provider's are left alone.
func (b *restBook) awake(servers []Server, logins Logins) (ready []Server, until time.Time) {
	b.mu.Lock()
	defer b.mu.Unlock()
	t := now()
	for _, s := range servers {
		p := exitProviderOf(s)
		rest := refusalRest[p]
		login, ok := logins.For(s)
		if rest == 0 || !ok {
			ready = append(ready, s)
			continue
		}
		live, last, mine := 0, time.Time{}, time.Time{}
		for file, at := range b.at[restKey(p, login)] {
			end := at.Add(rest)
			if !end.After(t) {
				continue
			}
			live++
			if end.After(last) {
				last = end
			}
			if file == exitKey(s) {
				mine = end
			}
		}
		if live > 1 {
			mine = last
		}
		if mine.IsZero() {
			ready = append(ready, s)
		} else if until.IsZero() || mine.Before(until) {
			until = mine
		}
	}
	return ready, until
}

// TurnedAwayError is a race lost to one or two exits refusing the account,
// which is all a pick of one server can ever show - too little to blame the
// account, and "try again" is the wrong advice for it. Until is when the
// exit is worth asking again, zero where nothing is known about that.
//
// Its text is what the phone reads: "turned-away: 1 of 1 NordVPN exits
// refused this account; until 1798218872".
type TurnedAwayError struct {
	Refused, Asked int
	By             map[string]int
	Until          time.Time
}

func (e *TurnedAwayError) Error() string {
	names := make([]string, 0, len(e.By))
	for p := range e.By {
		names = append(names, providerTitle(p))
	}
	sort.Strings(names)
	who := strings.Join(names, " and ")
	said := fmt.Sprintf("turned-away: %d of %d %s exits refused this account", e.Refused, e.Asked, who)
	if e.Asked == 0 {
		said = fmt.Sprintf("turned-away: %s exits refused this account a moment ago", who)
	}
	if !e.Until.IsZero() {
		said += fmt.Sprintf("; until %d", e.Until.Unix()+1)
	}
	return said
}
