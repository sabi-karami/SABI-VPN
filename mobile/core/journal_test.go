package core

import (
	"errors"
	"io"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func freshJournal(t *testing.T) *journal {
	was := theJournal
	theJournal = newJournal()
	t.Cleanup(func() {
		if theJournal.file != nil {
			theJournal.file.Close()
		}
		theJournal = was
	})
	return theJournal
}

func TestJournalLevels(t *testing.T) {
	freshJournal(t)
	Note(LogDetail, "conn", true, "x.com opened")
	Note(LogInfo, "app", false, "connected")
	Note(LogWarn, "dns", true, "x.com not answered")
	Note(LogError, "app", false, "failed")
	for level, want := range map[LogLevel]int{LogDetail: 4, LogInfo: 3, LogWarn: 2, LogError: 1} {
		if got := len(strings.Split(JournalText(level, 0), "\n")); got != want {
			t.Errorf("level %d gave %d lines, not %d", level, got, want)
		}
	}
	if got := JournalText(LogDetail, 1); !strings.HasSuffix(got, " E app: failed") {
		t.Errorf("the last line was %q", got)
	}
}

func TestJournalCountsTheSameLine(t *testing.T) {
	freshJournal(t)
	for i := 0; i < 5; i++ {
		Note(LogWarn, "conn", true, "x.com did not open")
	}
	if got := JournalText(LogWarn, 0); !strings.HasSuffix(got, "x.com did not open (5 times)") || strings.Contains(got, "\n") {
		t.Errorf("got %q", got)
	}
}

// An hour of connections must not push out what went wrong before it.
func TestJournalKeepsTheWarning(t *testing.T) {
	freshJournal(t)
	Note(LogWarn, "conn", true, "the reason")
	for i := 0; i < detailLines*2; i++ {
		Note(LogDetail, "conn", true, "site %d", i)
	}
	all := strings.Split(JournalText(LogDetail, 0), "\n")
	if !strings.Contains(all[0], "the reason") || len(all) != detailLines+1 {
		t.Errorf("%d lines, the first %q", len(all), all[0])
	}
}

func TestJournalDiskNamesNobody(t *testing.T) {
	dir := t.TempDir() // before the journal: it is emptied after the file is closed
	freshJournal(t)
	OpenJournal(dir, 3*3600+1800)
	Note(LogWarn, "conn", true, "secret.example did not open")
	Note(LogWarn, "app", false, "the exit stopped answering")
	b, _ := os.ReadFile(filepath.Join(dir, journalFile))
	if strings.Contains(string(b), "secret.example") || !strings.Contains(string(b), "the exit stopped answering") {
		t.Fatalf("on disk: %q", b)
	}
	// The next run reads it back, and goes on in the same file.
	theJournal.file.Close()
	theJournal = newJournal()
	Note(LogInfo, "app", false, "started")
	OpenJournal(dir, 3*3600+1800)
	got := strings.Split(JournalText(LogDetail, 0), "\n")
	if len(got) != 2 || !strings.Contains(got[0], "stopped answering") || !strings.Contains(got[1], "started") {
		t.Errorf("after a restart: %q", got)
	}
	ClearJournal()
	if b, _ := os.ReadFile(filepath.Join(dir, journalFile)); len(b) > 0 || JournalText(LogDetail, 0) != "" {
		t.Errorf("left after clearing: %q", b)
	}
}

func TestJournalFileStaysSmall(t *testing.T) {
	dir := t.TempDir() // before the journal: it is emptied after the file is closed
	freshJournal(t)
	OpenJournal(dir, 0)
	for i := 0; i < 6000; i++ {
		Note(LogInfo, "app", false, "line %d %s", i, strings.Repeat("a", 100))
	}
	st, err := os.Stat(filepath.Join(dir, journalFile))
	if err != nil || st.Size() > journalBytes+1000 {
		t.Fatalf("%v, %v", st, err)
	}
	b, _ := os.ReadFile(filepath.Join(dir, journalFile))
	if !strings.Contains(string(b), "line 5999 ") {
		t.Error("the newest line went")
	}
}

func TestFlowSaysNothingCameBack(t *testing.T) {
	now := time.Now()
	for _, c := range []struct {
		name  string
		f     *flow
		level LogLevel
		word  string
	}{
		{"answered", &flow{up: 500, down: 9000}, LogDetail, ""},
		{"never answered", &flow{up: 1800, waiting: 1800, waitingFrom: now.Add(-9 * time.Second)}, LogWarn, "NO ANSWER AT ALL"},
		{"stopped answering", &flow{up: 1800, down: 90, waiting: 900, waitingFrom: now.Add(-9 * time.Second)}, LogWarn, "WENT SILENT"},
		{"a goodbye", &flow{up: 1800, down: 90, waiting: 24, waitingFrom: now.Add(-9 * time.Second)}, LogDetail, ""},
		{"only just asked", &flow{up: 1800, waiting: 1800, waitingFrom: now.Add(-time.Second)}, LogDetail, ""},
		{"a write that hangs", &flow{writing: now.Add(-8 * time.Second)}, LogWarn, "SENDING STUCK"},
	} {
		level, how := c.f.verdict(now)
		if level != c.level || (c.word == "") != (how == "") || !strings.Contains(how, c.word) {
			t.Errorf("%s: level %d, %q", c.name, level, how)
		}
	}
}

func TestFlowEndsInTheLog(t *testing.T) {
	freshJournal(t)
	f := newFlow("31.13.84.174:443", "", "Instagram")
	f.called("i.instagram.com:443")
	f.sending(2000)
	f.sent(2000)
	f.waitingFrom = time.Now().Add(-10 * time.Second)
	f.ended("the app", io.EOF)
	got := JournalText(LogWarn, 0)
	for _, want := range []string{"i.instagram.com:443 [31.13.84.174:443] (Instagram)", "up 2.0 KB, down 0 B", "ended by the app", "NO ANSWER AT ALL"} {
		if !strings.Contains(got, want) {
			t.Errorf("%q is not in %q", want, got)
		}
	}
	// The addresses Go names in an error are in the line already.
	g := newFlow("1.2.3.4:443", "", "")
	g.ended("the app", &net.OpError{Op: "read", Net: "tcp", Err: errors.New("connection reset by peer")})
	if got := JournalText(LogDetail, 0); !strings.Contains(got, "ended by the app, connection reset by peer") {
		t.Errorf("got %q", got)
	}
	f.failed(errors.New("the exit said 403"))
	if got := JournalText(LogWarn, 1); !strings.Contains(got, "did not open") || !strings.Contains(got, "403") {
		t.Errorf("got %q", got)
	}
}

func TestAnswerAddrs(t *testing.T) {
	q := question("x.com")
	if questionName(q) != "x.com" || questionType(q) != 1 {
		t.Fatalf("the question reads as %q, type %d", questionName(q), questionType(q))
	}
	a := append([]byte(nil), q...)
	a[2], a[3], a[7] = 0x81, 0x80, 2
	// A CNAME to itself, then the address a filter hands out.
	a = append(a, 0xC0, 12, 0, 5, 0, 1, 0, 0, 0, 60, 0, 2, 0xC0, 12)
	a = append(a, 0xC0, 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 10, 10, 34, 35)
	got := answerAddrs(a)
	if len(got) != 1 || got[0] != netip.MustParseAddr("10.10.34.35") || answerCode(a) != 0 {
		t.Errorf("got %v, code %d", got, answerCode(a))
	}
	for n := range a {
		answerAddrs(a[:n]) // cut anywhere, it must not fall over
		questionType(a[:n])
	}
}
