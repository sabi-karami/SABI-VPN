package core

import (
	"errors"
	"fmt"
	"io"
	"net"
	"sort"
	"strings"
	"sync"
	"time"
)

// flow is one connection as the log tells it: what it was to, whose, how long
// it took to open, what went each way and, above all, how it ended.
//
// The case this is for is the one no error names. The exit opened the
// connection, the app sent its request, and nothing came back; the app gave up
// and tried again. Every step worked, the meter moves for other apps, and the
// only trace of it is a connection with bytes in one direction.
type flow struct {
	mu     sync.Mutex
	name   string // "x.com:443", or the address while no name is known
	addr   string
	app    string
	way    string // "exit" or "line"
	began  time.Time
	opened time.Duration

	up, down int64
	lastDown time.Time
	// What has been sent since the far end last said anything, and since when.
	waiting     int64
	waitingFrom time.Time
	slowest     time.Duration // the longest one write to the exit took
	writing     time.Time     // when the write going on now began
}

// noAnswerFor is how long a request may go unanswered before that is worth a
// line of its own.
const noAnswerFor = 5 * time.Second

func newFlow(addr, label, app string) *flow {
	f := &flow{name: label, addr: addr, app: app, way: "exit", began: time.Now()}
	if f.name == "" {
		f.name = addr
	}
	return f
}

func (f *flow) called(name string) {
	f.mu.Lock()
	if name != "" {
		f.name = name
	}
	f.mu.Unlock()
}

// sending is n bytes about to go to the exit, and sent is that they went. Told
// before as well: a write that hangs is the very thing to see.
func (f *flow) sending(n int) {
	now := time.Now()
	f.mu.Lock()
	if f.waiting == 0 {
		f.waitingFrom = now
	}
	f.waiting += int64(n)
	f.writing = now
	f.mu.Unlock()
}

func (f *flow) sent(n int) {
	f.mu.Lock()
	f.up += int64(n)
	f.slowest = max(f.slowest, time.Since(f.writing))
	f.writing = time.Time{}
	f.mu.Unlock()
}

func (f *flow) got(n int) {
	f.mu.Lock()
	f.down += int64(n)
	f.lastDown = time.Now()
	f.waiting = 0
	f.mu.Unlock()
}

func (f *flow) who() string {
	s := f.name
	if f.name != f.addr {
		s += " [" + f.addr + "]"
	}
	if f.app != "" {
		s += " (" + f.app + ")"
	}
	if f.way != "exit" {
		s += " by the bare line"
	}
	return s
}

// failed is a connection that never opened.
func (f *flow) failed(err error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	Note(LogWarn, "conn", true, "%s did not open in %s: %v", f.who(), lasted(time.Since(f.began)), err)
}

// ended is one that did, and is over. [by] is who ended it.
func (f *flow) ended(by string, err error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	level, how := f.verdict(time.Now())
	if err != nil && !errors.Is(err, io.EOF) && !errors.Is(err, net.ErrClosed) {
		// Without the two addresses Go puts in front: the line has them.
		var op *net.OpError
		if errors.As(err, &op) && op.Err != nil {
			err = op.Err
		}
		how += ", " + err.Error()
	}
	Note(level, "conn", true, "%s opened in %s, up %s, down %s, %s, ended by %s%s",
		f.who(), lasted(f.opened), size(f.up), size(f.down), lasted(time.Since(f.began)), by, how)
}

// verdict is what is wrong with it at this moment, if anything is.
func (f *flow) verdict(now time.Time) (LogLevel, string) {
	level, how := LogDetail, ""
	// A goodbye of a few bytes as the app closes is not a question.
	if f.waiting > 64 && now.Sub(f.waitingFrom) >= noAnswerFor {
		level = LogWarn
		if f.down == 0 {
			how = fmt.Sprintf(" - NO ANSWER AT ALL: %s sent, nothing back in %s", size(f.waiting), lasted(now.Sub(f.waitingFrom)))
		} else {
			how = fmt.Sprintf(" - WENT SILENT: %s sent after its last answer, waited %s", size(f.waiting), lasted(now.Sub(f.waitingFrom)))
		}
	}
	stuck := f.slowest
	if !f.writing.IsZero() {
		stuck = max(stuck, now.Sub(f.writing))
	}
	if stuck >= 3*time.Second {
		level = LogWarn
		how += fmt.Sprintf(" - SENDING STUCK for %s", lasted(stuck))
	}
	return level, how
}

// flows is what is open now.
type flows struct {
	mu  sync.Mutex
	all map[*flow]struct{}
}

func (s *flows) add(f *flow) {
	s.mu.Lock()
	if s.all == nil {
		s.all = map[*flow]struct{}{}
	}
	s.all[f] = struct{}{}
	s.mu.Unlock()
}

func (s *flows) drop(f *flow) {
	s.mu.Lock()
	delete(s.all, f)
	s.mu.Unlock()
}

// Text is the open connections, those waiting for an answer first.
func (s *flows) Text() string {
	s.mu.Lock()
	list := make([]*flow, 0, len(s.all))
	for f := range s.all {
		list = append(list, f)
	}
	s.mu.Unlock()
	type row struct {
		text string
		bad  bool
		age  time.Duration
	}
	now := time.Now()
	var rows []row
	for _, f := range list {
		f.mu.Lock()
		level, how := f.verdict(now)
		rows = append(rows, row{fmt.Sprintf("%s open %s, up %s, down %s%s",
			f.who(), lasted(now.Sub(f.began)), size(f.up), size(f.down), how), level >= LogWarn, now.Sub(f.began)})
		f.mu.Unlock()
	}
	sort.Slice(rows, func(i, k int) bool {
		if rows[i].bad != rows[k].bad {
			return rows[i].bad
		}
		return rows[i].age < rows[k].age
	})
	out := make([]string, len(rows))
	for i, r := range rows {
		out[i] = r.text
	}
	return strings.Join(out, "\n")
}

// lasted is a time as somebody reads it: 310ms, 12.4s, 3m20s.
func lasted(d time.Duration) string {
	switch {
	case d < time.Second:
		return d.Round(time.Millisecond).String()
	case d < time.Minute:
		return d.Round(100 * time.Millisecond).String()
	}
	return d.Round(time.Second).String()
}

func size(n int64) string {
	switch {
	case n < 1000:
		return fmt.Sprintf("%d B", n)
	case n < 1000*1000:
		return fmt.Sprintf("%.1f KB", float64(n)/1000)
	}
	return fmt.Sprintf("%.1f MB", float64(n)/1e6)
}
