package relay

import (
	"context"
	"errors"
	"time"

	"github.com/sabi-karami/SABI-VPN/mobile/core"
)

// The levels of the log, lowest first: every connection and lookup, what
// happened, what should have worked and did not, what stopped everything.
const (
	LogDetail = int(core.LogDetail)
	LogInfo   = int(core.LogInfo)
	LogWarn   = int(core.LogWarn)
	LogError  = int(core.LogError)
)

// OpenJournal keeps the log's lines in dir as well, without those that name a
// site or an app. offset is the phone's clock from UTC, in seconds.
func OpenJournal(dir string, offset int) { core.OpenJournal(dir, offset) }

// NoteLine is a line from the app's own half. sites says it names somewhere
// the person went, which keeps it off the disk.
func NoteLine(level int, area, text string, sites bool) {
	if level < LogDetail || level > LogError {
		return
	}
	core.Note(core.LogLevel(level), area, sites, "%s", text)
}

// JournalText is the last lines of at least this level, oldest first; most 0
// for all of them.
func JournalText(least, most int) string {
	return core.JournalText(core.LogLevel(min(max(least, LogDetail), LogError)), most)
}

func ClearJournal() { core.ClearJournal() }

// OpenText is the connections open now, those waiting for an answer first.
func (c *Client) OpenText() string {
	c.mu.Lock()
	t := c.tunnel
	c.mu.Unlock()
	if t == nil {
		return ""
	}
	return t.OpenText()
}

// Diagnose tries the sites people say do not open, through whatever is
// carrying, and writes what it found into the log. Blocking, up to about two
// minutes on an exit that answers nothing.
func (c *Client) Diagnose() error {
	c.mu.Lock()
	t := c.tunnel
	c.mu.Unlock()
	if t == nil {
		return errors.New("no tunnel is up")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 100*time.Second)
	defer cancel()
	core.Diagnose(ctx, t.Way())
	return nil
}
