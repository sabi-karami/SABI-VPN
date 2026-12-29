package core

import (
	"fmt"
	"io"
	"log"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

// What happened, line by line, for somebody who has to find out why something
// does not work without being at the phone.
//
// A phone's own log cannot be read by the app that wrote it for long, and the
// window's messages say only that something failed. This keeps both halves of
// the app in one list: the service's lines come in from Kotlin, the tunnel's
// from here.
//
// Two kinds of line, kept differently. One that names a site or an app is what
// a person did, and lives in memory only: it is gone with the process, and
// leaves the phone only when they send it. The rest is on disk as well, so a
// log sent after a crash says what led to it.
type LogLevel byte

const (
	LogDetail LogLevel = iota // every connection and every lookup
	LogInfo                   // connected, switched, stopped
	LogWarn                   // something that should have worked and did not
	LogError                  // nothing works because of it
)

const logLetters = "DIWE"

const (
	detailLines  = 3000 // the everyday lines
	noteLines    = 1000 // and the ones that say something, kept apart
	journalFile  = "journal.log"
	journalBytes = 256 << 10
	logStamp     = "2006-01-02 15:04:05.000"
)

type logLine struct {
	at    time.Time
	level LogLevel
	area  string
	text  string
	times int // the same thing again, soon after
}

// ring keeps the last so many lines.
type ring struct {
	lines []logLine
	next  int // where the oldest is, once it is full
	most  int
}

func (r *ring) push(l logLine) {
	if len(r.lines) < r.most {
		r.lines = append(r.lines, l)
		return
	}
	r.lines[r.next] = l
	r.next = (r.next + 1) % len(r.lines)
}

type journal struct {
	mu sync.Mutex
	// Apart, so an hour of connections cannot push out the one line that says
	// what went wrong.
	detail, notes ring

	zone *time.Location
	dir  string
	file *os.File
	size int64
}

var theJournal = newJournal()

func newJournal() *journal {
	return &journal{zone: time.UTC, detail: ring{most: detailLines}, notes: ring{most: noteLines}}
}

func (j *journal) ringOf(level LogLevel) *ring {
	if level == LogDetail {
		return &j.detail
	}
	return &j.notes
}

// OpenJournal starts keeping the lines that name nobody in dir as well, and
// reads back what the last run left there. The offset is the phone's own from
// UTC, in seconds: Go does not know it on Android.
func OpenJournal(dir string, offset int) {
	j := theJournal
	j.mu.Lock()
	defer j.mu.Unlock()
	j.zone = time.FixedZone("", offset)
	if j.dir == dir {
		return
	}
	first := j.dir == ""
	j.dir = dir
	if j.file != nil {
		j.file.Close()
		j.file = nil
	}
	path := filepath.Join(dir, journalFile)
	if b, err := os.ReadFile(path); err == nil && first {
		// Ordered by time when read, so before or after this run's makes no odds.
		for _, line := range strings.Split(string(b), "\n") {
			if l, ok := j.parse(line); ok {
				j.ringOf(l.level).push(l)
			}
		}
	}
	j.open()
	if first {
		// What the rest of the core says through the standard logger comes
		// here too, and goes on to wherever it went before.
		log.SetOutput(io.MultiWriter(log.Writer(), stdLog{}))
	}
}

func (j *journal) open() {
	f, err := os.OpenFile(filepath.Join(j.dir, journalFile), os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
	if err != nil {
		return
	}
	j.file = f
	if st, err := f.Stat(); err == nil {
		j.size = st.Size()
	}
}

type stdLog struct{}

func (stdLog) Write(p []byte) (int, error) {
	text := strings.TrimSpace(string(p))
	// The logger's own date, which these lines have already.
	if len(text) > 20 && text[4] == '/' && text[7] == '/' && text[13] == ':' {
		text = strings.TrimSpace(text[19:])
	}
	Note(LogWarn, "core", true, "%s", strings.TrimPrefix(text, "relay: "))
	return len(p), nil
}

// Note writes one line. Sites says that it names a site, an address or an app
// somebody used, and keeps it off the disk.
func Note(level LogLevel, area string, sites bool, format string, args ...any) {
	text := format
	if len(args) > 0 {
		text = fmt.Sprintf(format, args...)
	}
	text = strings.Join(strings.Fields(text), " ")
	if text == "" || level > LogError {
		return
	}
	if len(text) > 600 {
		text = strings.ToValidUTF8(text[:600], "")
	}
	j := theJournal
	j.mu.Lock()
	defer j.mu.Unlock()
	now := time.Now()

	// The same line again within the minute is a count and not a line: an app
	// that tries a dead site forty times would otherwise push out the reason.
	r := j.ringOf(level)
	for i := 1; i <= 24 && i <= len(r.lines); i++ {
		l := &r.lines[(r.next+len(r.lines)-i)%len(r.lines)]
		if now.Sub(l.at) > time.Minute {
			break
		}
		if l.level == level && l.area == area && l.text == text {
			l.times++
			return
		}
	}
	l := logLine{at: now, level: level, area: area, text: text, times: 1}
	r.push(l)
	if sites || j.file == nil || level < LogInfo {
		return
	}
	n, err := j.file.WriteString(j.line(l) + "\n")
	j.size += int64(n)
	if err == nil && j.size > journalBytes {
		j.shorten()
	}
}

func (j *journal) ordered() []logLine {
	all := append(append([]logLine(nil), j.detail.lines...), j.notes.lines...)
	sort.SliceStable(all, func(i, k int) bool { return all[i].at.Before(all[k].at) })
	return all
}

// shorten keeps the newer half of the file.
func (j *journal) shorten() {
	path := filepath.Join(j.dir, journalFile)
	j.file.Close()
	j.file = nil
	if b, err := os.ReadFile(path); err == nil {
		b = b[len(b)/2:]
		if i := strings.IndexByte(string(b), '\n'); i >= 0 {
			b = b[i+1:]
		}
		_ = os.WriteFile(path, b, 0o600)
	}
	j.open()
}

func (j *journal) line(l logLine) string {
	s := l.at.In(j.zone).Format(logStamp) + " " + logLetters[l.level:l.level+1] + " " + l.area + ": " + l.text
	if l.times > 1 {
		s += fmt.Sprintf(" (%d times)", l.times)
	}
	return s
}

func (j *journal) parse(s string) (logLine, bool) {
	s = strings.TrimRight(s, "\r")
	if len(s) < len(logStamp)+4 {
		return logLine{}, false
	}
	at, err := time.ParseInLocation(logStamp, s[:len(logStamp)], j.zone)
	level := strings.IndexByte(logLetters, s[len(logStamp)+1])
	area, text, ok := strings.Cut(s[len(logStamp)+3:], ": ")
	if err != nil || level < 0 || !ok {
		return logLine{}, false
	}
	return logLine{at: at, level: LogLevel(level), area: area, text: text, times: 1}, true
}

// JournalText is the last lines of at least this level, oldest first.
func JournalText(least LogLevel, most int) string {
	j := theJournal
	j.mu.Lock()
	defer j.mu.Unlock()
	var out []string
	for _, l := range j.ordered() {
		if l.level >= least {
			out = append(out, j.line(l))
		}
	}
	if most > 0 && len(out) > most {
		out = out[len(out)-most:]
	}
	return strings.Join(out, "\n")
}

// ClearJournal forgets all of it, on disk too.
func ClearJournal() {
	j := theJournal
	j.mu.Lock()
	defer j.mu.Unlock()
	j.detail.lines, j.detail.next = nil, 0
	j.notes.lines, j.notes.next = nil, 0
	if j.file != nil {
		j.file.Close()
		j.file = nil
		_ = os.Remove(filepath.Join(j.dir, journalFile))
		j.open()
	}
}
