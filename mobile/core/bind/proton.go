package relay

import (
	"context"
	"encoding/json"
	"errors"
	"sync"
	"time"

	"github.com/sabi-karami/SABI-VPN/mobile/core"
)

// Proton VPN sign-in, credential and fleet, for the phone. See core/proton.go
// for what each step is.
//
// A session crosses as one JSON text, which the app keeps sealed and gives
// back as it is. Proton replaces its tokens each time they are renewed, so
// that is a call of its own (ProtonRefreshJSON): what it answers is to be kept
// before it is used. A call that says `expired` wants that, and asking again.

// ProtonLogin is one sign-in, held here between its steps.
type ProtonLogin struct {
	mu sync.Mutex
	l  *core.ProtonLogin
}

// NewProtonLogin starts one. Nothing is asked until SubmitJSON.
func NewProtonLogin(username, password string) *ProtonLogin {
	return &ProtonLogin{l: core.NewProtonLogin(username, password)}
}

func protonNext(want, captcha string, err error) string {
	if err != nil {
		return protonRefusal(err)
	}
	return encode(struct {
		OK      bool   `json:"ok"`
		Next    string `json:"next"` // "captcha", "code" or "done"
		Captcha string `json:"captcha"`
	}{true, want, captcha})
}

// SubmitJSON sends the proof of the password, with the captcha's answer once
// there is one ("" before). Its `next` is what is wanted now: "captcha" (show
// `captcha`, then SubmitJSON its token), "code" (CodeJSON) or "done"
// (FinishJSON).
func (p *ProtonLogin) SubmitJSON(solved string, timeoutMs int) (out string) {
	defer said(&out)
	p.mu.Lock()
	defer p.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), 3*ms(timeoutMs))
	defer cancel()
	want, err := p.l.Submit(ctx, solved, ms(timeoutMs))
	return protonNext(want, p.l.Captcha, err)
}

// CodeJSON sends the two-factor code.
func (p *ProtonLogin) CodeJSON(digits string, timeoutMs int) (out string) {
	defer said(&out)
	p.mu.Lock()
	defer p.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), 3*ms(timeoutMs))
	defer cancel()
	want, err := p.l.Code(ctx, digits, ms(timeoutMs))
	return protonNext(want, "", err)
}

// FinishJSON hands over the session, to be kept, and the account's name.
func (p *ProtonLogin) FinishJSON(timeoutMs int) (out string) {
	defer said(&out)
	p.mu.Lock()
	defer p.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), 3*ms(timeoutMs))
	defer cancel()
	s, name, err := p.l.Finish(ctx, ms(timeoutMs))
	if err != nil {
		return protonRefusal(err)
	}
	return protonSessionOut(s, name)
}

// Drop gives the sign-in up, ending whatever it had got from Proton.
func (p *ProtonLogin) Drop() {
	go func() { // a request may be holding it
		p.mu.Lock()
		defer p.mu.Unlock()
		p.l.Drop()
	}()
}

func protonSessionOut(s core.ProtonSession, name string) string {
	b, err := json.Marshal(s)
	if err != nil {
		return refused("could not keep that sign-in")
	}
	return encode(struct {
		OK      bool       `json:"ok"`
		Session string     `json:"session"`
		Name    string     `json:"name"`
		Plan    protonPlan `json:"plan"`
	}{true, string(b), name, protonPlanOf(s)})
}

// protonPlan is kept on the account, in the shape Windscribe's is.
type protonPlan struct {
	Premium bool   `json:"premium"`
	Usage   string `json:"usage"`
}

func protonPlanOf(s core.ProtonSession) protonPlan { return protonPlan{s.Tier > 0, s.Said()} }

func protonSession(text string) (core.ProtonSession, error) {
	var s core.ProtonSession
	if err := json.Unmarshal([]byte(text), &s); err != nil || s.UID == "" || s.Refresh == "" {
		return s, errors.New("Sign in to Proton VPN again.")
	}
	return s, nil
}

// ProtonRefreshJSON renews a session's tokens. The one given is dead once
// this has answered.
func ProtonRefreshJSON(session string, timeoutMs int) (out string) {
	defer said(&out)
	s, err := protonSession(session)
	if err != nil {
		return protonRefusal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*ms(timeoutMs))
	defer cancel()
	s, err = core.ProtonRefresh(ctx, s, ms(timeoutMs))
	if err != nil {
		return protonRefusal(err)
	}
	return protonSessionOut(s, "")
}

// ProtonPassJSON buys a credential for the exits. SetProtonLogin hands it to
// them.
func ProtonPassJSON(session string, timeoutMs int) (out string) {
	defer said(&out)
	s, err := protonSession(session)
	if err != nil {
		return protonRefusal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*ms(timeoutMs))
	defer cancel()
	p, err := core.ProtonFetchPass(ctx, s, ms(timeoutMs))
	if err != nil {
		return protonRefusal(err)
	}
	return encode(struct {
		OK       bool   `json:"ok"`
		User     string `json:"user"`
		Password string `json:"password"`
		Seconds  int    `json:"seconds"`
	}{true, p.User, p.Password, p.Seconds})
}

// ProtonPlanJSON asks Proton what the account's plan is now.
func ProtonPlanJSON(session string, timeoutMs int) (out string) {
	defer said(&out)
	s, err := protonSession(session)
	if err != nil {
		return protonRefusal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*ms(timeoutMs))
	defer cancel()
	s, err = core.ProtonPlan(ctx, s, ms(timeoutMs))
	if err != nil {
		return protonRefusal(err)
	}
	return protonSessionOut(s, "")
}

// ProtonFleetTier is which of Proton's two lists the servers on this phone
// came from: "free" or "pro".
func ProtonFleetTier() string { return core.ProtonFleetTier() }

// SetProtonLogin is the credential in use now. Every Proton exit, including
// the one a tunnel is already carrying through, sends it on its next CONNECT.
func SetProtonLogin(user, password string) { core.SetProtonLogin(user, password) }

// ProtonPassMarginSeconds is how long before a credential ends it should be
// replaced.
func ProtonPassMarginSeconds() int { return int(core.ProtonPassMargin / time.Second) }

// ProtonServersJSON makes the pinned folder's Proton exits exactly what Proton
// lists for this account. The plan is asked about first: one bought since the
// sign-in opens more of the list, one that ended closes it. `session` in the
// answer carries it, to be kept. perCity is how many of each city's servers to
// keep, 0 for the usual number.
func ProtonServersJSON(session string, timeoutMs, perCity int) (out string) {
	defer said(&out)
	s, err := protonSession(session)
	if err != nil {
		return protonRefusal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 4*ms(timeoutMs))
	defer cancel()
	s, err = core.ProtonPlan(ctx, s, ms(timeoutMs))
	if err != nil {
		return protonRefusal(err)
	}
	fleet, err := core.ProtonServers(ctx, s, core.CleanProtonPerCity(perCity), ms(timeoutMs))
	if err != nil {
		return protonRefusal(err)
	}
	did, err := core.WriteProtonConfigs(ctx, core.PinnedDir(), fleet, nil)
	if err != nil {
		return protonRefusal(err)
	}
	core.NoteProtonFleet(s.Tier)
	b, _ := json.Marshal(s)
	return encode(struct {
		OK bool `json:"ok"`
		core.ProtonWritten
		Session string     `json:"session"`
		Plan    protonPlan `json:"plan"`
	}{true, did, string(b), protonPlanOf(s)})
}

// ProtonEnd ends a session at Proton, for an account removed here.
func ProtonEnd(session string, timeoutMs int) {
	s, err := protonSession(session)
	if err != nil {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*ms(timeoutMs))
	defer cancel()
	_ = core.ProtonEnd(ctx, s, ms(timeoutMs))
}

func protonRefusal(err error) string {
	var pe *core.ProtonError
	if !errors.As(err, &pe) {
		return refused(err.Error())
	}
	return encode(struct {
		OK         bool   `json:"ok"`
		Error      string `json:"error"`
		Code       int    `json:"code"`
		Status     int    `json:"status"`
		Expired    bool   `json:"expired"` // the access token ran out: renew it
		Over       bool   `json:"over"`    // the sign-in is no more
		RetryAfter int    `json:"retryAfter"`
	}{false, pe.Message, pe.Code, pe.Status, pe.Status == 401 && !pe.SessionOver(),
		pe.SessionOver(), pe.RetryAfter})
}
