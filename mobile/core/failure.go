package core

import (
	"errors"
	"fmt"
	"io"
	"net"
	"regexp"
	"sort"
	"strings"
	"sync"
	"syscall"
)

// Why an exit did not answer, as something to act on. A race that found
// nothing said "all-refused" whatever had happened: the same words for a
// phone with no internet and for a line that filters the place. The kinds
// and their wording are app/engine.py's failure_kind.

var answeredWith = regexp.MustCompile(`HTTP/\S+ (\d{3})`)

// FailureKind is one exit's failure as one of the few things it can mean.
func FailureKind(err error) string {
	if err == nil {
		return ""
	}
	said := err.Error()
	is := func(codes ...syscall.Errno) bool {
		for _, c := range codes {
			if errors.Is(err, c) {
				return true
			}
		}
		return false
	}
	var slow net.Error
	switch {
	case strings.Contains(said, REFUSED):
		return "refused"
	case errors.Is(err, ErrFiltered):
		return "filtered"
	case is(syscall.ENETUNREACH, syscall.EHOSTUNREACH, syscall.ENETDOWN):
		return "no internet"
	case is(syscall.EPERM, syscall.EACCES):
		return "blocked on this phone"
	case errors.As(err, &slow) && slow.Timeout(), is(syscall.ETIMEDOUT),
		strings.Contains(said, "timeout"), strings.Contains(said, "deadline"):
		return "timed out"
	case is(syscall.ECONNREFUSED):
		return "not listening"
	case errors.Is(err, ErrTargetRefused):
		if m := answeredWith.FindStringSubmatch(said); m != nil {
			return "answered " + m[1]
		}
	case strings.Contains(said, "certificate"):
		return "bad certificate"
	case is(syscall.ECONNRESET, syscall.ECONNABORTED, syscall.EPIPE),
		errors.Is(err, io.EOF), errors.Is(err, io.ErrUnexpectedEOF),
		strings.Contains(said, "closed the connection"):
		return "hung up"
	}
	return "other"
}

// AllRefusedError is ErrAllRefused with what the exits said, counted by
// kind: "all-refused: 6 timed out, 2 filtered".
type AllRefusedError struct{ Kinds map[string]int }

func (e *AllRefusedError) Is(target error) bool { return target == ErrAllRefused }

func (e *AllRefusedError) Error() string {
	kinds := make([]string, 0, len(e.Kinds))
	for k := range e.Kinds {
		kinds = append(kinds, k)
	}
	if len(kinds) == 0 {
		return ErrAllRefused.Error()
	}
	sort.Slice(kinds, func(i, j int) bool {
		if e.Kinds[kinds[i]] != e.Kinds[kinds[j]] {
			return e.Kinds[kinds[i]] > e.Kinds[kinds[j]]
		}
		return kinds[i] < kinds[j]
	})
	for i, k := range kinds {
		kinds[i] = fmt.Sprintf("%d %s", e.Kinds[k], k)
	}
	return ErrAllRefused.Error() + ": " + strings.Join(kinds, ", ")
}

// failuresKept is how many exits' own words are kept of one race.
const failuresKept = 12

var lastFailures struct {
	sync.Mutex
	said []string
	more int
}

func forgetFailures() {
	lastFailures.Lock()
	defer lastFailures.Unlock()
	lastFailures.said, lastFailures.more = nil, 0
}

func keepFailure(s Server, err error) {
	lastFailures.Lock()
	defer lastFailures.Unlock()
	if len(lastFailures.said) >= failuresKept {
		lastFailures.more++
		return
	}
	// The place and the provider, not the file: a file somebody added has
	// whatever name they gave it.
	where := strings.Trim(s.Country+"-"+s.City, "-") + " " + providerTitle(exitProviderOf(s))
	lastFailures.said = append(lastFailures.said,
		strings.TrimSpace(where)+": "+strings.Join(strings.Fields(err.Error()), " "))
}

// LastFailures is what each exit said in the last race, one a line, for the
// phone's log of failed connects.
func LastFailures() string {
	lastFailures.Lock()
	defer lastFailures.Unlock()
	said := append([]string(nil), lastFailures.said...)
	if lastFailures.more > 0 {
		said = append(said, fmt.Sprintf("and %d more", lastFailures.more))
	}
	return strings.Join(said, "\n")
}
