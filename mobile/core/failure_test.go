package core

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"strings"
	"syscall"
	"testing"
	"time"
)

func TestAFailureIsNamed(t *testing.T) {
	dial := func(e error) error {
		return &net.OpError{Op: "dial", Net: "tcp", Err: os.NewSyscallError("connect", e)}
	}
	for _, c := range []struct {
		err  error
		want string
	}{
		{errors.New("Get x: " + REFUSED), "refused"},
		{fmt.Errorf("1.2.3.4: %w", ErrFiltered), "filtered"},
		{dial(syscall.ENETUNREACH), "no internet"},
		{dial(syscall.EHOSTUNREACH), "no internet"},
		{dial(syscall.EPERM), "blocked on this phone"},
		{&net.OpError{Op: "dial", Err: os.ErrDeadlineExceeded}, "timed out"},
		{errors.New("i/o timeout"), "timed out"},
		{dial(syscall.ECONNREFUSED), "not listening"},
		{fmt.Errorf("%w: HTTP/1.1 403 Forbidden", ErrTargetRefused), "answered 403"},
		{errors.New("the certificate at 1.2.3.4 does not verify: x"), "bad certificate"},
		{dial(syscall.ECONNRESET), "hung up"},
		{fmt.Errorf("the exit closed the connection on CONNECT: %w", io.EOF), "hung up"},
		{errors.New("something new"), "other"},
	} {
		if got := FailureKind(c.err); got != c.want {
			t.Errorf("%v: %q, want %q", c.err, got, c.want)
		}
	}
}

func TestARaceThatFindsNothingSaysWhy(t *testing.T) {
	restClock(t)
	n := 0
	withAsk(t, func(Server) error {
		if n++; n <= 2 {
			return syscall.ENETUNREACH
		}
		return errors.New("i/o timeout")
	})
	servers := pool(15, "surfshark")
	servers[0].Country, servers[0].City, servers[0].File = "de", "ber", "my home box.ovpn"
	_, err := Race(context.Background(), servers, both, time.Second, 1, nil)
	if !errors.Is(err, ErrAllRefused) || err.Error() != "all-refused: 13 timed out, 2 no internet" {
		t.Fatalf("said %v", err)
	}
	said := strings.Split(LastFailures(), "\n")
	if len(said) != failuresKept+1 || !strings.HasPrefix(said[0], "de-ber Surfshark: ") ||
		said[failuresKept] != "and 3 more" {
		t.Fatalf("kept %q", said)
	}
	// The next race starts with nothing of this one.
	withAsk(t, func(Server) error { return nil })
	if _, err := Race(context.Background(), servers[:1], both, time.Second, 1, nil); err != nil || LastFailures() != "" {
		t.Fatalf("left over: %v %q", err, LastFailures())
	}
}
