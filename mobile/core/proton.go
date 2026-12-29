package core

// Proton VPN, on a phone. A port of app/proton.py, which was measured against
// a real account on 2026-12-26; read its opening comment for what each step
// is and why. In short:
//
// Each exit is an HTTPS CONNECT proxy opened with a username and password, like
// Surfshark's and Windscribe's. Three things differ. The credential lasts ten
// minutes and is replaced under a tunnel that is up (SetProtonLogin). The port
// is part of which exit it is - one machine carries several, in different
// countries - so it is in the config's name (Server.ProxyPort). And the name
// has to be sent: with no SNI the proxy hangs up during the handshake.
//
// A person signs in with their username and password in SABI-VPN's own form; only
// a proof of the password is sent (protonsrp.go). Proton then asks for a
// captcha, solved by the person on Proton's page inside the app, and for a
// two-factor code when the account has one.
//
// The session that makes is the phone's to keep. Proton replaces the refresh
// token each time it is used, so whoever calls ProtonRefresh has to keep what
// comes back before using it, and one session cannot live on two devices.

import (
	"context"
	"crypto/sha1"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

const (
	protonHost = "account.proton.me"
	protonAPI  = "https://" + protonHost + "/api/"

	// The extension the proxy credential is asked for as: it is given to
	// nothing else (5003). The current one is in config.ts of the extension's
	// source; the desktop's copy is APP_VERSION in app/proton.py.
	protonExtension = "browser-vpn@1.3.17"
	// What Proton's own client library calls itself when it is in no Proton
	// app. The extension may not sign in with a password (2011).
	protonSignInAs = "Other"

	// ProtonProxyPort is where the first of a machine's exits answers; the
	// others are that plus their label.
	ProtonProxyPort = 4443
	protonSuffix    = ".protonvpn.net"
	// protonMark tells a Proton config from the others:
	// "nl-ams.pv.4445.node-nl-01.protonvpn.net_1.2.3.4.ovpn".
	protonMark = ".pv."

	// ProtonPassMargin is how long before a credential ends it is replaced.
	// 1200 s is what the extension asks for; Proton gives 600.
	ProtonPassMargin  = 240 * time.Second
	protonPassSeconds = 1200

	// protonPerCity is how many exits are written for each city when nobody has
	// chosen: each one kept is one more a test has to ask.
	protonPerCity    = 3
	maxProtonPerCity = 50

	// Secure Core, Tor and the private gateways of a business.
	protonLeftOut = 1 | 2 | 32
	// "Only servers up to tier 2 support HTTP proxy" - the extension.
	protonMaxTier = 2

	protonHumanNeeded, protonHumanRefused = 9001, 12087
	protonWrongLogin                      = 8002
	protonNeedsUpdate                     = 5003
	protonSessionGone                     = 10013
)

// -- the credential in use ---------------------------------------------------

// protonLogin is the Basic value every Proton exit sends now. The app renews
// it and says so here; each exit reads it afresh for each CONNECT, so a tunnel
// already up keeps working.
var protonLogin atomic.Pointer[string]

// SetProtonLogin hands the core the current credential.
func SetProtonLogin(user, password string) {
	if user == "" || password == "" {
		protonLogin.Store(nil)
		return
	}
	v := base64.StdEncoding.EncodeToString([]byte(user + ":" + password))
	protonLogin.Store(&v)
}

var protonPortIn = regexp.MustCompile(`\.pv\.(\d{2,5})\.`)

// protonPort is the port a Proton config names, or the first one.
func protonPort(file string) int {
	if m := protonPortIn.FindStringSubmatch(file); m != nil {
		if n, err := strconv.Atoi(m[1]); err == nil && n < 65536 {
			return n
		}
	}
	return ProtonProxyPort
}

// ExitPort is where one exit takes the proxy: its provider's port, except that
// Proton's is each exit's own and is read from its config's name.
func ExitPort(provider, file string) int {
	if provider == "proton" {
		return protonPort(file)
	}
	return ProxyPortFor(provider)
}

// ProxyPort is ExitPort for a server of the catalogue.
func (s Server) ProxyPort() int { return ExitPort(s.Provider, s.File) }

// -- talking to Proton -------------------------------------------------------

// ProtonError is something between here and Proton saying no. Status is the
// HTTP status, Code Proton's own number when it gave one.
type ProtonError struct {
	Message    string
	Status     int
	Code       int
	RetryAfter int // seconds
	Captcha    string
	human      []string
}

func (e *ProtonError) Error() string { return e.Message }

// SessionOver is Proton having ended the sign-in: only signing in again helps.
func (e *ProtonError) SessionOver() bool { return e.Code == protonSessionGone }

func protonCode(err error) int {
	var pe *ProtonError
	if errors.As(err, &pe) {
		return pe.Code
	}
	return 0
}

// protonFetch is fetchAll, as a variable so a test can be Proton.
var protonFetch = fetchAll

// ProtonSession is what a sign-in is kept as. UID names it and is no secret;
// Access lasts an hour or so, Refresh until it is used.
type ProtonSession struct {
	UID     string `json:"uid"`
	Access  string `json:"access"`
	Refresh string `json:"refresh"`
	App     string `json:"app"`
	Tier    int    `json:"tier"`
	Plan    string `json:"plan"`
}

func (s ProtonSession) whole() bool { return s.UID != "" && s.Access != "" && s.Refresh != "" }

func (s ProtonSession) headers() map[string]string {
	app := s.App
	if app == "" {
		app = protonSignInAs
	}
	return map[string]string{"x-pm-appversion": app, "x-pm-uid": s.UID,
		"Authorization": "Bearer " + s.Access, "x-pm-max-tier": strconv.Itoa(s.Tier)}
}

// protonCall is one request, answered into got or refused as a *ProtonError.
func protonCall(ctx context.Context, method, path string, body any,
	headers map[string]string, timeout time.Duration, got any) error {

	head := map[string]string{"Accept": "application/json", "User-Agent": "SABI-VPN",
		"x-pm-appversion": protonSignInAs}
	for k, v := range headers {
		head[k] = v
	}
	var payload []byte
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return err
		}
		payload = b
		head["Content-Type"] = "application/json"
	}
	status, answered, raw, err := protonFetch(ctx, protonHost, protonAPI+path, method, head, payload, timeout)
	if err != nil {
		said := "Could not reach Proton - " + err.Error()
		if LiveWay() == nil {
			said += ". Add a Firefox VPN account first, which signs in on a filtered line, or connect SABI-VPN. " +
				"Then try again: the request will go through it."
		}
		return &ProtonError{Message: said}
	}
	if status < 400 {
		if got == nil {
			return nil
		}
		if err := json.Unmarshal(raw, got); err != nil {
			return &ProtonError{Message: "Proton's answer was not in a shape this app knows.", Status: status}
		}
		return nil
	}
	var no struct {
		Code    int
		Error   string
		Details struct {
			HumanVerificationToken   string
			HumanVerificationMethods []string
			WebURL                   string `json:"WebUrl"`
		}
	}
	_ = json.Unmarshal(raw, &no)
	e := &ProtonError{Message: no.Error, Status: status, Code: no.Code}
	switch {
	case no.Code == protonNeedsUpdate:
		e.Message = "Proton no longer takes the version of its extension that SABI-VPN asks as. Update SABI-VPN."
	case no.Error == "":
		e.Message = fmt.Sprintf("Proton answered %d.", status)
	}
	e.RetryAfter, _ = strconv.Atoi(answered.Get("Retry-After"))
	e.human = no.Details.HumanVerificationMethods
	e.Captcha = protonCaptcha(no.Details.WebURL, no.Details.HumanVerificationToken)
	return e
}

// protonCaptcha is the page a captcha is solved on, if what was sent is
// Proton's. `embed` is how Proton's own apps open it: without it the page also
// hands the answer to Proton itself, and an answer is good for one use.
func protonCaptcha(web, token string) string {
	asked := url.Values{"methods": {"captcha"}, "token": {token}}
	if u, err := url.Parse(web); err == nil && u.Scheme == "https" && u.Host == "verify.proton.me" {
		asked = u.Query()
	}
	if asked.Get("token") == "" {
		return ""
	}
	asked.Set("embed", "true")
	return "https://verify.proton.me/?" + asked.Encode()
}

// -- signing in --------------------------------------------------------------

// ProtonLogin is one sign-in, from a password to a session.
//
// Submit and Code answer with what is wanted next: "captcha" (solve Captcha,
// then Submit its token), "code" (then Code) or "done" (then Finish). The
// password is not kept past the first Submit, only the proof of it.
type ProtonLogin struct {
	Captcha string

	username, password string
	proof              map[string]string
	expected           []byte
	session            ProtonSession
}

// NewProtonLogin starts one. Nothing is asked until Submit.
func NewProtonLogin(username, password string) *ProtonLogin {
	return &ProtonLogin{username: strings.TrimSpace(username), password: password}
}

func (l *ProtonLogin) prove(ctx context.Context, head map[string]string, timeout time.Duration) error {
	var info struct {
		Modulus, ServerEphemeral, Salt, SRPSession string
		Version                                    int
	}
	if err := protonCall(ctx, "POST", "auth/info", map[string]string{"Username": l.username},
		head, timeout, &info); err != nil {
		return err
	}
	modulus, err := openModulus(info.Modulus, protonModulusKey)
	if err != nil {
		return srpError(err)
	}
	salt, err1 := base64.StdEncoding.DecodeString(info.Salt)
	challenge, err2 := base64.StdEncoding.DecodeString(info.ServerEphemeral)
	if err1 != nil || err2 != nil {
		return srpError(errors.New("its numbers could not be read"))
	}
	p, err := srpProve(l.password, modulus, salt, challenge, info.Version, nil)
	if err != nil {
		return srpError(err)
	}
	l.password, l.expected = "", p.Expected
	l.proof = map[string]string{"Username": l.username,
		"ClientEphemeral": base64.StdEncoding.EncodeToString(p.Ephemeral),
		"ClientProof":     base64.StdEncoding.EncodeToString(p.Proof),
		"SRPSession":      info.SRPSession}
	return nil
}

// Submit sends the proof, with the captcha's answer once there is one.
func (l *ProtonLogin) Submit(ctx context.Context, solved string, timeout time.Duration) (string, error) {
	head := map[string]string{}
	if solved != "" {
		head["x-pm-human-verification-token"] = solved
		head["x-pm-human-verification-token-type"] = "captcha"
	}
	var got struct {
		UID, AccessToken, RefreshToken, ServerProof string
		TwoFA                                       struct{ Enabled int } `json:"2FA"`
	}
	var err error
	if l.proof == nil {
		err = l.prove(ctx, head, timeout)
	}
	if err == nil {
		err = protonCall(ctx, "POST", "auth", l.proof, head, timeout, &got)
	}
	var pe *ProtonError
	if errors.As(err, &pe) {
		switch pe.Code {
		case protonHumanNeeded, protonHumanRefused:
			// An answer that was not taken - it lasts minutes - is refused
			// with no new captcha beside it: one is given to the proof sent
			// without an answer (2026-12-26).
			if pe.Captcha == "" && solved != "" {
				return l.Submit(ctx, "", timeout)
			}
			for _, m := range pe.human {
				if m == "captcha" && pe.Captcha != "" {
					l.Captcha = pe.Captcha
					return "captcha", nil
				}
			}
			pe.Message = "Proton wants to check this sign-in in a way SABI-VPN cannot show. " +
				"Sign in once at account.proton.me, then try again here."
		case protonWrongLogin:
			pe.Message = "Proton did not accept that username and password."
		}
	}
	if err != nil {
		return "", err
	}
	proved, _ := base64.StdEncoding.DecodeString(got.ServerProof)
	if len(l.expected) == 0 || string(proved) != string(l.expected) {
		return "", &ProtonError{Message: "What answered could not show it is Proton. Nothing was signed in."}
	}
	l.session = ProtonSession{UID: got.UID, Access: got.AccessToken, Refresh: got.RefreshToken, App: protonSignInAs}
	if !l.session.whole() {
		return "", &ProtonError{Message: "Proton handed over no session."}
	}
	// 1 is a code from an app, 2 a security key.
	switch {
	case got.TwoFA.Enabled&1 != 0:
		return "code", nil
	case got.TwoFA.Enabled != 0:
		l.Drop()
		return "", &ProtonError{Message: "This Proton account opens only with a security key, which SABI-VPN " +
			"cannot use. Add an authenticator app to it at account.proton.me."}
	}
	return "done", nil
}

// Code sends the two-factor code.
func (l *ProtonLogin) Code(ctx context.Context, digits string, timeout time.Duration) (string, error) {
	err := protonCall(ctx, "POST", "auth/2fa", map[string]string{"TwoFactorCode": digits},
		l.session.headers(), timeout, nil)
	var pe *ProtonError
	if errors.As(err, &pe) && pe.Code == protonWrongLogin && pe.Status != 401 {
		pe.Message = "That code was not accepted. Type the one showing now."
	}
	if err != nil {
		return "", err
	}
	return "done", nil
}

// Finish hands over the session and the name to show for the account. One that
// turns out to be of no use here is ended instead.
func (l *ProtonLogin) Finish(ctx context.Context, timeout time.Duration) (ProtonSession, string, error) {
	s, err := ProtonPlan(ctx, l.session, timeout)
	if err != nil {
		l.Drop()
		return ProtonSession{}, "", err
	}
	name := l.username
	var who struct{ User struct{ Email, Name string } }
	// Only a name to show; the session works without.
	if protonCall(ctx, "GET", "core/v4/users", nil, s.headers(), timeout, &who) == nil {
		if who.User.Email != "" {
			name = who.User.Email
		} else if who.User.Name != "" {
			name = who.User.Name
		}
	}
	l.session = ProtonSession{}
	return s, name, nil
}

// Drop forgets the sign-in and ends its session, if it got one, without
// waiting for that.
func (l *ProtonLogin) Drop() {
	s := l.session
	l.session, l.password, l.proof, l.expected = ProtonSession{}, "", nil, nil
	if s.whole() {
		go ProtonEnd(context.Background(), s, 10*time.Second)
	}
}

// ProtonEnd ends a session at Proton. Left alive it stays in the account's
// list of sessions.
func ProtonEnd(ctx context.Context, s ProtonSession, timeout time.Duration) error {
	return protonCall(ctx, "DELETE", "auth", nil, s.headers(), timeout, nil)
}

// ProtonRefresh buys new tokens. The old refresh token is dead once this has
// answered: keep the new session before using it.
func ProtonRefresh(ctx context.Context, s ProtonSession, timeout time.Duration) (ProtonSession, error) {
	head := s.headers()
	delete(head, "Authorization")
	var got struct{ AccessToken, RefreshToken string }
	err := protonCall(ctx, "POST", "auth/refresh", map[string]string{
		"UID": s.UID, "ResponseType": "token", "GrantType": "refresh_token",
		"RefreshToken": s.Refresh, "RedirectURI": "https://protonvpn.com"}, head, timeout, &got)
	if protonCode(err) == protonSessionGone {
		var pe *ProtonError
		errors.As(err, &pe)
		pe.Message = "Proton has ended this sign-in. Sign in to Proton VPN again in Settings."
	}
	if err != nil {
		return s, err
	}
	if got.AccessToken == "" || got.RefreshToken == "" {
		return s, &ProtonError{Message: "Proton did not renew the sign-in."}
	}
	s.Access, s.Refresh = got.AccessToken, got.RefreshToken
	return s, nil
}

// ProtonPlan is the session with the highest tier of server it may open; 0 is
// a free account.
func ProtonPlan(ctx context.Context, s ProtonSession, timeout time.Duration) (ProtonSession, error) {
	var got struct {
		VPN struct {
			MaxTier             int
			PlanTitle, PlanName string
		}
	}
	if err := protonCall(ctx, "GET", "vpn/v2", nil, s.headers(), timeout, &got); err != nil {
		return s, err
	}
	s.Tier, s.Plan = got.VPN.MaxTier, got.VPN.PlanTitle
	if s.Plan == "" {
		s.Plan = got.VPN.PlanName
	}
	return s, nil
}

// Said is what to call the plan on the account's row.
func (s ProtonSession) Said() string {
	switch {
	case s.Tier <= 0:
		return "Free"
	case s.Plan == "":
		return "Paid"
	}
	return s.Plan
}

// ProtonPass is a credential for the exits.
type ProtonPass struct {
	User, Password string
	Seconds        int // how long it lasts from now
}

// ProtonFetchPass buys one. The one request made as Proton's extension.
func ProtonFetchPass(ctx context.Context, s ProtonSession, timeout time.Duration) (ProtonPass, error) {
	head := s.headers()
	head["x-pm-appversion"] = protonExtension
	var got struct {
		Username, Password string
		Expire             int
	}
	if err := protonCall(ctx, "GET", fmt.Sprintf("vpn/v1/browser/token?Duration=%d", protonPassSeconds),
		nil, head, timeout, &got); err != nil {
		return ProtonPass{}, err
	}
	if got.Username == "" || got.Password == "" {
		return ProtonPass{}, &ProtonError{Message: "Proton sent no credential for its servers."}
	}
	if got.Expire <= 0 {
		got.Expire = protonPassSeconds
	}
	return ProtonPass{got.Username, got.Password, got.Expire}, nil
}

// -- the fleet ---------------------------------------------------------------

// protonLogical is one entry of Proton's list, as far as it is read here.
type protonLogical struct {
	Name, City, ExitCountry string
	Tier, Features          int
	Servers                 []struct {
		Domain, EntryIP string
		Label           any
		Status          int
		ServicesDown    int
	}
}

// ProtonServer is one exit worth writing.
type ProtonServer struct {
	Country, City, CityCode, Name, Host, IP string
	Port                                    int

	order [sha1.Size]byte
	again int
}

var twoLetters = regexp.MustCompile(`^[a-z]{2}$`)

// protonPick is the exits worth writing for an account of this tier. Proton's
// free and paid lists share no server: a free account opens tier 0 and nothing
// else, and a paid one is not given those, which are the crowded ones.
//
// The list says nothing about load, so which few of a city's hundred are taken
// is decided by a hash salted with the account: the same ones every time for
// one person, and not the same ones for everybody. Different machines before a
// second exit of the same one.
func protonPick(logicals []protonLogical, tier, perCity int, salt string) []ProtonServer {
	if tier > protonMaxTier {
		tier = protonMaxTier
	}
	var all []ProtonServer
	seen := map[string]bool{}
	var places [][2]string
	for _, l := range logicals {
		if l.Tier > tier || (l.Tier > 0) != (tier > 0) || l.Features&protonLeftOut != 0 {
			continue
		}
		// Proton writes UK where the rest of the list this joins has GB.
		country := Canon(strings.ToLower(l.ExitCountry))
		if country == "uk" {
			country = "gb"
		}
		if !twoLetters.MatchString(country) {
			continue
		}
		city := l.City
		if city == "" {
			city = CountryName(country)
		}
		for _, s := range l.Servers {
			host := strings.ToLower(s.Domain)
			label := 0
			switch v := s.Label.(type) {
			case string:
				label, _ = strconv.Atoi(v)
			case float64:
				label = int(v)
			}
			port := ProtonProxyPort + label
			id := fmt.Sprintf("%s %d", host, port)
			if !strings.HasSuffix(host, protonSuffix) || label < 0 || port > 65535 ||
				s.Status <= 0 || s.ServicesDown&3 != 0 || seen[id] {
				continue
			}
			seen[id] = true
			ip := s.EntryIP
			if !nordIPv4.MatchString(ip) {
				ip = ""
			}
			all = append(all, ProtonServer{Country: country, City: city, Name: l.Name, Host: host,
				Port: port, IP: ip, order: sha1.Sum([]byte(salt + " " + id))})
			places = append(places, [2]string{country, city})
		}
	}
	codes := cityCodes(places)
	sort.Slice(all, func(i, j int) bool { return string(all[i].order[:]) < string(all[j].order[:]) })
	byCity := map[[2]string][]ProtonServer{}
	nth := map[string]int{}
	for _, s := range all {
		place := [2]string{s.Country, s.City}
		s.CityCode = codes[place]
		s.again = nth[s.Country+s.City+s.Host]
		nth[s.Country+s.City+s.Host]++
		byCity[place] = append(byCity[place], s)
	}
	var out []ProtonServer
	for _, group := range byCity {
		sort.SliceStable(group, func(i, j int) bool { return group[i].again < group[j].again })
		if perCity > 0 && len(group) > perCity {
			group = group[:perCity]
		}
		out = append(out, group...)
	}
	sort.Slice(out, func(i, j int) bool { return protonConfigName(out[i]) < protonConfigName(out[j]) })
	return out
}

// CleanProtonPerCity is a per-city setting as it may be used: 1 to
// maxProtonPerCity, and three for anything below that.
func CleanProtonPerCity(n int) int {
	switch {
	case n < 1:
		return protonPerCity
	case n > maxProtonPerCity:
		return maxProtonPerCity
	}
	return n
}

// ProtonServers is what Proton lists for this account, perCity to a city.
func ProtonServers(ctx context.Context, s ProtonSession, perCity int, timeout time.Duration) ([]ProtonServer, error) {
	var got struct{ LogicalServers []protonLogical }
	if err := protonCall(ctx, "GET", "vpn/v2/logicals", nil, s.headers(), timeout, &got); err != nil {
		return nil, err
	}
	out := protonPick(got.LogicalServers, s.Tier, perCity, s.UID)
	if len(out) == 0 {
		return nil, &ProtonError{Message: "Proton listed no servers this account can use."}
	}
	return out, nil
}

func protonConfigName(s ProtonServer) string {
	return fmt.Sprintf("%s-%s%s%d.%s_%s.ovpn", s.Country, s.CityCode, protonMark, s.Port, s.Host, s.IP)
}

// protonConfigText is a pinned config in the shape ReadConfig reads.
func protonConfigText(s ProtonServer) string {
	return fmt.Sprintf("# pinned from Proton VPN's server list on %s\n"+
		"#   %s -> %s\n"+
		"# Proton VPN exit %s - this app talks to the HTTPS proxy on the port below and never runs OpenVPN against it.\n"+
		"client\ndev tun\nproto tcp\nremote %s %d\n",
		time.Now().Format("2006-01-02 15:04"), s.Host, s.IP, s.Name, s.IP, s.Port)
}

// ProtonMetaPath is the sidecar the picker reads city names from.
func ProtonMetaPath() string { return filepath.Join(StateDir(), "proton-meta.json") }

func protonFleetPath() string { return filepath.Join(StateDir(), "proton-fleet.json") }

// ProtonFleetTier is which list the configs on disk came from, TierFree or
// TierPro. Pro when nothing was recorded.
func ProtonFleetTier() string {
	var got struct {
		Tier string `json:"tier"`
	}
	if b, err := os.ReadFile(protonFleetPath()); err == nil &&
		json.Unmarshal(b, &got) == nil && got.Tier == TierFree {
		return TierFree
	}
	return TierPro
}

// NoteProtonFleet records it, once the configs are written.
func NoteProtonFleet(tier int) {
	name := TierPro
	if tier <= 0 {
		name = TierFree
	}
	_ = os.WriteFile(protonFleetPath(), []byte(`{"tier":"`+name+`"}`), 0o644)
}

// ProtonWritten is what a fetch of the list did to the folder.
type ProtonWritten struct {
	Folder     string `json:"folder"`
	Total      int    `json:"total"`
	Countries  int    `json:"countries"`
	Written    int    `json:"written"`
	Removed    int    `json:"removed"`
	Unresolved int    `json:"unresolved"`
}

// WriteProtonConfigs makes the folder's Proton exits exactly these, already
// pinned. Every `.pv.` file is this module's own, so one Proton no longer
// lists - or that has moved - is taken away; nothing else is touched. lookup
// finds the address of a server listed without one; nil is the usual way.
func WriteProtonConfigs(ctx context.Context, dest string, fleet []ProtonServer,
	lookup func(context.Context, string) string) (ProtonWritten, error) {

	out := ProtonWritten{Folder: dest}
	if lookup == nil {
		lookup = fxResolve
	}
	found := map[string]string{}
	for _, s := range fleet {
		if s.IP == "" {
			found[s.Host] = ""
		}
	}
	var wg sync.WaitGroup
	var mu sync.Mutex
	gate := make(chan struct{}, 8)
	hosts := make([]string, 0, len(found))
	for host := range found {
		hosts = append(hosts, host)
	}
	for _, host := range hosts {
		wg.Add(1)
		gate <- struct{}{}
		go func(host string) {
			defer wg.Done()
			defer func() { <-gate }()
			one, cancel := context.WithTimeout(ctx, 8*time.Second)
			defer cancel()
			ip := lookup(one, host)
			mu.Lock()
			found[host] = ip
			mu.Unlock()
		}(host)
	}
	wg.Wait()

	wanted := map[string]ProtonServer{}
	notes := map[string]WsNote{}
	countries := map[string]bool{}
	for _, s := range fleet {
		if s.IP == "" {
			s.IP = found[s.Host]
		}
		if s.IP == "" {
			out.Unresolved++
			continue
		}
		name := protonConfigName(s)
		wanted[name] = s
		notes[ConfigStem(name)] = WsNote{City: s.City, Host: s.Host}
		countries[s.Country] = true
	}
	if len(wanted) == 0 {
		return out, &ProtonError{Message: "None of Proton's server names could be resolved from here. " +
			"Add a Firefox VPN account or connect SABI-VPN first, then try again."}
	}
	if err := os.MkdirAll(dest, 0o755); err != nil {
		return out, err
	}
	entries, err := os.ReadDir(dest)
	if err != nil {
		return out, err
	}
	have := map[string]bool{}
	for _, e := range entries {
		name := e.Name()
		if e.IsDir() || !strings.HasSuffix(name, ".ovpn") || !strings.Contains(name, protonMark) {
			continue
		}
		// A timed copy ("01.8s-de-ber.pv....") is the same exit.
		if _, ok := wanted[BaseName(name)]; ok {
			have[BaseName(name)] = true
		} else if os.Remove(filepath.Join(dest, name)) == nil {
			out.Removed++
		}
	}
	out.Total, out.Countries = len(wanted), len(countries)
	for name, s := range wanted {
		if have[name] {
			continue
		}
		if err := os.WriteFile(filepath.Join(dest, name), []byte(protonConfigText(s)), 0o644); err != nil {
			return out, err // the phone is full; the rest would fail too
		}
		out.Written++
	}
	if b, err := json.Marshal(notes); err == nil {
		_ = os.MkdirAll(StateDir(), 0o755)
		tmp := ProtonMetaPath() + ".tmp"
		if os.WriteFile(tmp, b, 0o644) == nil {
			_ = os.Rename(tmp, ProtonMetaPath())
		}
	}
	return out, nil
}

// LoadProtonMeta reads the sidecar, keyed by ConfigStem.
func LoadProtonMeta() map[string]WsNote {
	out := map[string]WsNote{}
	if b, err := os.ReadFile(ProtonMetaPath()); err == nil {
		_ = json.Unmarshal(b, &out)
	}
	return out
}
