package core

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"
)

// restClock starts from an empty book and a clock the test moves.
func restClock(t *testing.T) *time.Time {
	at := time.Unix(1_800_000_000, 0)
	was := resting
	resting, now = &restBook{at: map[string]map[string]time.Time{}}, func() time.Time { return at }
	t.Cleanup(func() { resting, now = was, time.Now })
	return &at
}

func TestARefusalIsSaidAndRested(t *testing.T) {
	clock := restClock(t)
	var asked []string
	takes := map[string]bool{}
	withAsk(t, func(s Server) error {
		asked = append(asked, s.File)
		if takes[s.File] {
			return nil
		}
		return errors.New(REFUSED)
	})
	nord := pool(3, "nordvpn")
	surf := pool(1, "surfshark")
	logins := Logins{"nordvpn": {User: "n", Password: "p"}, "surfshark": {User: "u", Password: "p"}}
	press := func(l Logins, s ...Server) string {
		asked = nil
		_, err := Race(context.Background(), s, l, time.Second, 1, nil)
		if err == nil {
			return ""
		}
		return err.Error()
	}

	until := clock.Add(4*time.Minute).Unix() + 1
	if got, want := press(logins, nord[0]), fmt.Sprintf(
		"turned-away: 1 of 1 NordVPN exits refused this account; until %d", until); got != want {
		t.Fatalf("said %q, want %q", got, want)
	}
	*clock = clock.Add(time.Minute)
	if got := press(logins, nord[0]); len(asked) != 0 ||
		!strings.HasPrefix(got, "turned-away: NordVPN") || !strings.HasSuffix(got, fmt.Sprint(until)) {
		t.Fatalf("pressed again: asked %v, said %q", asked, got)
	}
	// In a pool, only the one that refused is left out.
	takes[nord[2].File] = true
	if got := press(logins, nord[0], nord[2]); got != "" || len(asked) != 1 {
		t.Fatalf("the other one: asked %v, said %q", asked, got)
	}
	// Let in: nothing is resting any more.
	press(logins, nord[0])
	if len(asked) != 1 {
		t.Fatal("being let in should clear the rest")
	}
	press(logins, nord[1])
	if got := press(logins, nord[2]); len(asked) != 0 || got == "" {
		t.Fatalf("two that refused are the account: asked %v, said %q", asked, got)
	}
	// Another account of the same provider is a new question.
	other := Logins{"nordvpn": {User: "second", Password: "p"}}
	if got := press(other, nord[2]); got != "" {
		t.Fatalf("another account: %q", got)
	}
	// And after the wait, so is this one.
	*clock = clock.Add(4*time.Minute + time.Second)
	if got := press(logins, nord[2]); got != "" {
		t.Fatalf("after the wait: %q", got)
	}
	// Surfshark's are not waited out.
	for i := 0; i < 2; i++ {
		if got := press(logins, surf[0]); got != "turned-away: 1 of 1 Surfshark exits refused this account" || len(asked) != 1 {
			t.Fatalf("surfshark: asked %v, said %q", asked, got)
		}
	}
}
