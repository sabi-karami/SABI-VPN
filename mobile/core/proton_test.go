package core

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"math/big"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// A modulus as Proton signed and sent it (2026-12-26). Public.
const protonModulus = `-----BEGIN PGP SIGNED MESSAGE-----
Hash: SHA256

U9FCAwsjLrmGL4kTDiN4KAcE+t3g71UpItQZI84hmmqGRXOIC6KJgB4KZGgTjC9DLgp9xKHLTB1IDQ0yH8zD6nn9tQNS0KJK4yuvsxSr6pRFBjhJ1gb0lk3PW/d4PDFkrAIVcGPKPCzE9pMmOu79cJ9B2G15Adm4zpCY0Wd+LH+uPGPuBiO1RJmYiatwg0ac80KV/hnebw4Ag6vbCOg9AsFkAAJSS8vE4NqeK7ziaDdgKOqKognajPgXvyiyAG4EioDGaD2t74m2VZvJsXS9OI/eEXGmL0v5FVCEWr2RO3g0qETLEv6hqUtlC+MCpVgn7jgTGHq4rIapGnvqtYy+qg==
-----BEGIN PGP SIGNATURE-----
Version: ProtonMail
Comment: https://protonmail.com

wl4EARYIABAFAlwB1j4JEDUFhcTpUY8mAAAHugD9GIC2usTLTFpUCZ695nB8
JGVQEqpTXjQF9ibU0Loq4nABAM1nVoDvdyoIN/s+g2HgpTrQZx/web0AIxpa
IpH5ZUEJ
=dhFT
-----END PGP SIGNATURE-----`

// The numbers app/protonsrp.py works out from the same secrets; it agreed with
// Proton's own implementation.
func TestProtonProofIsProtons(t *testing.T) {
	modulus, err := openModulus(protonModulus, protonModulusKey)
	if err != nil {
		t.Fatal(err)
	}
	secret := make([]byte, 32)
	for i := range secret {
		secret[i] = byte(i + 1)
	}
	for _, c := range []struct{ password, challenge, mine, proof, expected string }{
		{"corr\u00e9ct horse", "whxBCB5dCjm/nT8QwNbOQB4uZrzdCz8a1eS249rcK60MHD8QblSfmAV5mIA0QuN8oHIisTfDG5AI7FEaimi0lTf/VYIqSrjUULYbR95o/+uNk3uR8A747GvxPAXz14CEqREZlmcncOQEAPOaubGGN8RsSawKEeS1BQ/pUPXkR8y6TPgN3RTjmNFqVsbGiaVzHosvGRsN1me1RbSBZ+rImO7cK2AWFAefCRou0G3IFawKRoIK44KC8JvR0b3XyASlgB5Zeh4+IY7FB5LFEq1VSAAFYSxWbLFdEKNlpl2Gd75jzF8ELOAg5SYV6faKKAbtBNBk4YFpln7anxfGggVwkg==",
			"221e40fb2e786117c9d23577b5716719f8e7b64fe94303a0f5550c52e96accc4",
			"0c66eebf3ce217012fd80dbf85c5348d672451214bcfd406c90a882186b04947",
			"0a4a8652df9cb3456f38d147568f382766ef9698ae108260d1e07845b7cae43b"},
		// Longer than bcrypt reads.
		{strings.Repeat("x", 80), "6uZhva2qc5vKPNcmwNf9KtoevTulDshaYVMFoF7ZqF/TQriZLWhkHh7uoYM338V6BWJx3dTZM9QWvgSJrMbnqAdiEuzVXpE2uh7IabX0wobrFjRSrGqqXPJ9NDEHPimszYRyHWn2cv/pBC3FnbvVlKW6hKbbKPLkR7dtQ5itjA8tJfqlig6ZQsIct4+SNoMmMX9Fq+oIudAtOwuoTwyJUabmPLW53KCCTC6grriB73Q8TwSjqVfwnSKsTVRvRgP6jC9cvF0ka5Ow9eKs/CirN7yHDexKHv0r48J0ObeZI0YE5PCg/86mmy7FxNyWD//3kCTc2sLQvjL2f+aJBE6RWg==",
			"221e40fb2e786117c9d23577b5716719f8e7b64fe94303a0f5550c52e96accc4",
			"be81cb039be327fe388bc29ce6f21ada64e2905bfb3f650ea05eb2ee328dc611",
			"4b26713e32073e3e8f2255f1f02e033cbd31320e32a32e53ba8311ac0b1183fb"},
	} {
		b, _ := base64.StdEncoding.DecodeString(c.challenge)
		got, err := srpProve(c.password, modulus, []byte("0123456789"), b, 4, secret)
		if err != nil {
			t.Fatal(err)
		}
		sum := func(b []byte) string { s := sha256.Sum256(b); return hex.EncodeToString(s[:]) }
		if sum(got.Ephemeral) != c.mine || sum(got.Proof) != c.proof || sum(got.Expected) != c.expected {
			t.Errorf("another proof than Proton's for %q", c.password)
		}
	}
	if _, err := srpProve("p", modulus, []byte("0123456789"), make([]byte, 256), 4, nil); err == nil {
		t.Error("a server's number of zero was used")
	}
	if _, err := srpProve("p", modulus, []byte("0123456789"), modulus, 2, nil); err == nil {
		t.Error("an old account's way of signing in was not refused")
	}
}

func TestProtonModulusMustBeSigned(t *testing.T) {
	at := strings.Index(protonModulus, "\n\n") + 40
	other := byte('A')
	if protonModulus[at] == 'A' {
		other = 'B'
	}
	bad := protonModulus[:at] + string(other) + protonModulus[at+1:]
	for name, text := range map[string]string{"changed": bad, "empty": "", "cut short": protonModulus[:400],
		"no signature": strings.Split(protonModulus, "-----BEGIN PGP SIG")[0]} {
		if _, err := openModulus(text, protonModulusKey); err == nil {
			t.Errorf("%s: taken", name)
		}
	}
	if _, err := openModulus(strings.ReplaceAll(protonModulus, "\n", "\r\n"), protonModulusKey); err != nil {
		t.Errorf("with Windows line ends: %v", err)
	}
}

// fakeProton answers as Proton did, with the server's half of the sign-in.
type fakeProton struct {
	t                    *testing.T
	password             string
	captcha, twoFA, lies bool

	n, v, b, bigB *big.Int
	calls         []string
	proofs        []string
	heads         map[string]map[string]string
	refreshes     int
	list          string
}

func (f *fakeProton) install() {
	f.heads = map[string]map[string]string{}
	old := protonFetch
	f.t.Cleanup(func() { protonFetch = old })
	protonFetch = func(_ context.Context, host, url, method string, h map[string]string, body []byte,
		_ time.Duration) (int, http.Header, []byte, error) {
		path, _, _ := strings.Cut(strings.TrimPrefix(url, protonAPI), "?")
		f.calls = append(f.calls, method+" "+path)
		f.heads[path] = h
		var in map[string]string
		_ = json.Unmarshal(body, &in)
		status, answer := f.answer(method, path, h, in)
		return status, http.Header{}, []byte(answer), nil
	}
}

func (f *fakeProton) answer(method, path string, h map[string]string, in map[string]string) (int, string) {
	b64 := base64.StdEncoding.EncodeToString
	raw := func(s string) []byte { b, _ := base64.StdEncoding.DecodeString(s); return b }
	switch path {
	case "auth/info":
		modulus, _ := openModulus(protonModulus, protonModulusKey)
		x, _ := protonPasswordHash(f.password, []byte("0123456789"), modulus)
		f.n = srpNum(modulus)
		g := big.NewInt(2)
		f.v = new(big.Int).Exp(g, srpNum(x), f.n)
		f.b = big.NewInt(0).SetBit(big.NewInt(12345), 400, 1)
		k := srpNum(srpHash(srpRaw(g), modulus))
		f.bigB = new(big.Int).Exp(g, f.b, f.n)
		f.bigB.Add(f.bigB, k.Mul(k, f.v)).Mod(f.bigB, f.n)
		return 200, must(map[string]any{"Version": 4, "Modulus": protonModulus, "SRPSession": "srp",
			"Salt": b64([]byte("0123456789")), "ServerEphemeral": b64(srpRaw(f.bigB))})
	case "auth":
		if method == "DELETE" {
			return 200, `{"Code":1000}`
		}
		f.proofs = append(f.proofs, in["ClientProof"])
		if h["x-pm-human-verification-token"] == "stale" {
			return 422, `{"Code":12087,"Error":"Invalid verification token","Details":{}}`
		}
		if f.captcha && h["x-pm-human-verification-token"] != "solved" {
			return 422, `{"Code":9001,"Error":"Human verification required","Details":{` +
				`"HumanVerificationToken":"q","HumanVerificationMethods":["captcha"],` +
				`"WebUrl":"https://verify.proton.me/?methods=captcha&token=q"}}`
		}
		a := raw(in["ClientEphemeral"])
		u := srpNum(srpHash(a, srpRaw(f.bigB)))
		s := new(big.Int).Exp(f.v, u, f.n)
		s.Mul(s, srpNum(a)).Exp(s, f.b, f.n)
		proof := srpHash(a, srpRaw(f.bigB), srpRaw(s))
		if b64(proof) != in["ClientProof"] {
			return 422, `{"Code":8002,"Error":"Incorrect login credentials"}`
		}
		answer := b64(srpHash(a, proof, srpRaw(s)))
		if f.lies {
			answer = b64([]byte("somebody else"))
		}
		two := 0
		if f.twoFA {
			two = 1
		}
		return 200, must(map[string]any{"UID": "u1", "AccessToken": "a1", "RefreshToken": "r1",
			"ServerProof": answer, "2FA": map[string]int{"Enabled": two}})
	case "auth/2fa":
		if in["TwoFactorCode"] != "123456" {
			return 422, `{"Code":8002,"Error":"Incorrect code"}`
		}
		return 200, `{"Code":1000}`
	case "auth/refresh":
		f.refreshes++
		if in["RefreshToken"] != "r1" {
			return 422, `{"Code":10013,"Error":"Invalid refresh token"}`
		}
		return 200, `{"AccessToken":"a2","RefreshToken":"r2"}`
	case "vpn/v2":
		return 200, `{"VPN":{"MaxTier":2,"PlanTitle":"VPN Plus"}}`
	case "core/v4/users":
		return 200, `{"User":{"Email":"someone@proton.me"}}`
	case "vpn/v1/browser/token":
		if h["Authorization"] == "Bearer old" {
			return 401, `{"Code":401,"Error":"Invalid access token"}`
		}
		if h["x-pm-appversion"] != protonExtension {
			return 400, `{"Code":5003,"Error":"Platform expected to be in [Browser]"}`
		}
		return 200, `{"Username":"pu","Password":"pp","Expire":600}`
	case "vpn/v2/logicals":
		return 200, f.list
	}
	return 404, `{"Code":404,"Error":"no such place"}`
}

func must(v any) string { b, _ := json.Marshal(v); return string(b) }

func TestProtonSignIn(t *testing.T) {
	ctx := context.Background()
	f := &fakeProton{t: t, password: "right", captcha: true, twoFA: true}
	f.install()
	l := NewProtonLogin(" someone ", "right")
	want, err := l.Submit(ctx, "", time.Second)
	if want != "captcha" || err != nil {
		t.Fatalf("%q %v", want, err)
	}
	// embed: or the page spends the answer itself.
	if l.Captcha != "https://verify.proton.me/?embed=true&methods=captcha&token=q" {
		t.Errorf("captcha page %q", l.Captcha)
	}
	if l.password != "" {
		t.Error("the password was kept after the proof was made")
	}
	// An answer that came too late gets another captcha, not the end.
	l.Captcha = ""
	if want, err = l.Submit(ctx, "stale", time.Second); want != "captcha" || err != nil || l.Captcha == "" {
		t.Fatalf("a stale answer: %q %v", want, err)
	}
	if want, err = l.Submit(ctx, "solved", time.Second); want != "code" || err != nil {
		t.Fatalf("%q %v", want, err)
	}
	if len(f.proofs) != 4 || f.proofs[0] != f.proofs[3] {
		t.Error("the answer went with another proof than the one that was asked about")
	}
	if _, err = l.Code(ctx, "000000", time.Second); err == nil || !strings.Contains(err.Error(), "not accepted") {
		t.Errorf("a wrong code said %v", err)
	}
	if want, err = l.Code(ctx, "123456", time.Second); want != "done" || err != nil {
		t.Fatalf("%q %v", want, err)
	}
	s, name, err := l.Finish(ctx, time.Second)
	if err != nil || name != "someone@proton.me" ||
		s != (ProtonSession{"u1", "a1", "r1", protonSignInAs, 2, "VPN Plus"}) {
		t.Fatalf("%+v %q %v", s, name, err)
	}
	for path, h := range f.heads {
		if h["x-pm-appversion"] != protonSignInAs {
			t.Errorf("%s was asked as %s", path, h["x-pm-appversion"])
		}
	}
}

func TestProtonSignInRefusals(t *testing.T) {
	ctx := context.Background()
	f := &fakeProton{t: t, password: "right"}
	f.install()
	if _, err := NewProtonLogin("someone", "wrong").Submit(ctx, "", time.Second); protonCode(err) != protonWrongLogin ||
		!strings.Contains(err.Error(), "did not accept") {
		t.Errorf("a wrong password said %v", err)
	}
	f.lies = true
	if _, err := NewProtonLogin("someone", "right").Submit(ctx, "", time.Second); err == nil ||
		!strings.Contains(err.Error(), "could not show it is Proton") {
		t.Errorf("a server that did not know the password was believed: %v", err)
	}
	if got := protonCaptcha("https://verify.proton.me.evil.test/?token=x", "q"); got !=
		"https://verify.proton.me/?embed=true&methods=captcha&token=q" {
		t.Errorf("somebody else's page: %s", got)
	}
	if protonCaptcha("", "") != "" {
		t.Error("a captcha with no token")
	}
}

func TestProtonPassAndRefresh(t *testing.T) {
	ctx := context.Background()
	f := &fakeProton{t: t}
	f.install()
	s := ProtonSession{UID: "u1", Access: "old", Refresh: "r1", App: protonSignInAs, Tier: 2}
	_, err := ProtonFetchPass(ctx, s, time.Second)
	var pe *ProtonError
	if !errors.As(err, &pe) || pe.Status != 401 || pe.SessionOver() {
		t.Fatalf("an access token that ran out said %v", err)
	}
	s, err = ProtonRefresh(ctx, s, time.Second)
	if err != nil || s.Access != "a2" || s.Refresh != "r2" || s.Tier != 2 {
		t.Fatalf("%+v %v", s, err)
	}
	if f.heads["auth/refresh"]["Authorization"] != "" {
		t.Error("the dead access token went with the refresh")
	}
	if p, err := ProtonFetchPass(ctx, s, time.Second); err != nil || p != (ProtonPass{"pu", "pp", 600}) {
		t.Fatalf("%+v %v", p, err)
	}
	// The one that was spent.
	if _, err = ProtonRefresh(ctx, s, time.Second); !errors.As(err, &pe) || !pe.SessionOver() {
		t.Errorf("a sign-in Proton ended said %v", err)
	}
}

const protonList = `{"LogicalServers":[
 {"Name":"NL#1","City":"Amsterdam","ExitCountry":"NL","Tier":2,"Features":0,"Servers":[
  {"Domain":"node-nl-01.protonvpn.net","EntryIP":"203.0.113.1","Label":"0","Status":1,"ServicesDown":0},
  {"Domain":"node-nl-01.protonvpn.net","EntryIP":"203.0.113.1","Label":"2","Status":1,"ServicesDown":0},
  {"Domain":"node-nl-02.protonvpn.net","EntryIP":"203.0.113.2","Label":"","Status":1,"ServicesDown":0},
  {"Domain":"node-nl-03.protonvpn.net","EntryIP":"203.0.113.3","Label":"0","Status":0},
  {"Domain":"node-nl-04.protonvpn.net","EntryIP":"203.0.113.4","Label":"0","Status":1,"ServicesDown":2},
  {"Domain":"node-nl-05.elsewhere.test","EntryIP":"203.0.113.5","Label":"0","Status":1}]},
 {"Name":"UK#7","City":"London","ExitCountry":"UK","Tier":0,"Features":0,"Servers":[
  {"Domain":"node-uk-01.protonvpn.net","EntryIP":"","Label":"0","Status":1}]},
 {"Name":"CH-NL#1","City":"Amsterdam","ExitCountry":"NL","Tier":2,"Features":1,"Servers":[
  {"Domain":"node-ch-01.protonvpn.net","EntryIP":"203.0.113.9","Label":"0","Status":1}]},
 {"Name":"US#3","City":"Dallas","ExitCountry":"US","Tier":3,"Features":0,"Servers":[
  {"Domain":"node-us-01.protonvpn.net","EntryIP":"203.0.113.8","Label":"0","Status":1}]}]}`

func TestProtonFleetIsWritten(t *testing.T) {
	SetDataDir(t.TempDir())
	ctx := context.Background()
	f := &fakeProton{t: t, list: protonList}
	f.install()
	s := ProtonSession{UID: "u1", Access: "a", Refresh: "r", Tier: 2}
	fleet, err := ProtonServers(ctx, s, 10, time.Second)
	if err != nil || len(fleet) != 3 {
		t.Fatalf("%d exits, %v", len(fleet), err)
	}
	// Two machines before a second exit of one.
	if two, _ := ProtonServers(ctx, s, 2, time.Second); len(two) != 2 || two[0].Host == two[1].Host {
		t.Errorf("two a city: %+v", two)
	}
	// A free account gets the free servers, which no paid one was given above.
	free, err := ProtonServers(ctx, ProtonSession{UID: "u1"}, 10, time.Second)
	if err != nil || len(free) != 1 || free[0].Host != "node-uk-01.protonvpn.net" {
		t.Fatalf("free: %+v %v", free, err)
	}
	if a, b, c := (ProtonSession{Plan: "x"}).Said(), (ProtonSession{Tier: 2, Plan: "VPN Plus"}).Said(),
		(ProtonSession{Tier: 2}).Said(); a != "Free" || b != "VPN Plus" || c != "Paid" {
		t.Errorf("plans said %q %q %q", a, b, c)
	}
	os.MkdirAll(StateDir(), 0o755)
	if ProtonFleetTier() != TierPro {
		t.Error("nothing recorded reads as the free list")
	}
	NoteProtonFleet(0)
	if ProtonFleetTier() != TierFree {
		t.Error("the free list was not remembered")
	}
	NoteProtonFleet(2)
	if ProtonFleetTier() != TierPro {
		t.Error("the paid list was not remembered")
	}

	dest := t.TempDir()
	for _, name := range []string{"de-ber.pv.4443.node-de-01.protonvpn.net_203.0.113.7.ovpn",
		"01.8s-nl-ams.pv.4445.node-nl-01.protonvpn.net_203.0.113.1.ovpn",
		"de-fra.prod.surfshark.com_203.0.113.6.ovpn"} {
		os.WriteFile(filepath.Join(dest, name), []byte(protonConfigText(ProtonServer{
			Host: "node-nl-01.protonvpn.net", IP: "203.0.113.1", Port: 4445})), 0o644)
	}
	look := func(_ context.Context, host string) string { return "203.0.113.20" }
	did, err := WriteProtonConfigs(ctx, dest, append(fleet, free...), look)
	if err != nil || did.Total != 4 || did.Countries != 2 || did.Written != 3 || did.Removed != 1 {
		t.Fatalf("%+v %v", did, err)
	}
	if _, err := os.Stat(filepath.Join(dest, "de-fra.prod.surfshark.com_203.0.113.6.ovpn")); err != nil {
		t.Error("another provider's config was touched")
	}
	c, err := Scan(dest)
	if err != nil {
		t.Fatal(err)
	}
	ports := map[string]int{}
	for _, x := range c.Servers() {
		if x.Provider == "proton" {
			ports[x.Name+" "+x.Addr+" "+x.Country] = ports[x.Name+" "+x.Addr+" "+x.Country] + x.ProxyPort()
		}
	}
	if len(ports) != 3 || ports["node-nl-01.protonvpn.net 203.0.113.1 nl"] != 4443+4445 ||
		ports["node-uk-01.protonvpn.net 203.0.113.20 uk"] != 4443 {
		t.Errorf("read back as %v", ports)
	}
	if n := LoadNotes()["gb-lon.pv.4443.node-uk-01.protonvpn.net"]; n.City != "London" {
		t.Errorf("notes %+v", LoadNotes())
	}
}

func TestProtonPerCityIsThreeUnlessChosen(t *testing.T) {
	for n, want := range map[int]int{-1: 3, 0: 3, 1: 1, 3: 3, 10: 10, 999: maxProtonPerCity} {
		if got := CleanProtonPerCity(n); got != want {
			t.Errorf("%d a city became %d, not %d", n, got, want)
		}
	}
}

func TestProtonExitPort(t *testing.T) {
	for _, c := range []struct {
		provider, file string
		port           int
	}{
		{"proton", "nl-ams.pv.4445.node-nl-01.protonvpn.net_1.2.3.4.ovpn", 4445},
		{"proton", "", 4443},
		{"surfshark", "de-fra.prod.surfshark.com_1.2.3.4.ovpn", 443},
		{"nordvpn", "de-ber.nv.de1.proxy.nordvpn.com_1.2.3.4.ovpn", 89},
		{"firefox", "de-muc.fx.muc139.m1.fastly-masque.net_1.2.3.4.ovpn", 2499},
	} {
		if got := ExitPort(c.provider, c.file); got != c.port {
			t.Errorf("%s %s: %d, want %d", c.provider, c.file, got, c.port)
		}
	}
}

// The credential is replaced under a tunnel that is up, and only Proton's
// exits send it.
func TestProtonCredentialIsTheNewest(t *testing.T) {
	t.Cleanup(func() { SetProtonLogin("", "") })
	basic := func(up string) string { return "Basic " + base64.StdEncoding.EncodeToString([]byte(up)) }
	e := NewExit("1.2.3.4", "node-nl-01.protonvpn.net", "u", "p")
	if e.authz() != basic("u:p") {
		t.Error("with nothing newer, its own")
	}
	SetProtonLogin("u2", "p2")
	if e.authz() != basic("u2:p2") {
		t.Error("the old credential was sent")
	}
	if NewExit("1.2.3.4", "de-fra.prod.surfshark.com", "u", "p").authz() != basic("u:p") {
		t.Error("another provider's exit was sent Proton's credential")
	}
	if NewExit("1.2.3.4", "node.protonvpn.net.evil.test", "u", "p").isProton() {
		t.Error("not Proton's name")
	}
}

// Proton's proxy hangs up on a handshake that names nobody.
func TestProtonExitSendsItsName(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	got := make(chan string, 2)
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			buf := make([]byte, 4096)
			n, _ := io.ReadAtLeast(c, buf, 100)
			got <- sniFrom(buf[:n])
			c.Close()
		}
	}()
	for name, want := range map[string]string{"node-nl-01.protonvpn.net": "node-nl-01.protonvpn.net",
		"de-fra.prod.surfshark.com": ""} {
		e := NewExit("127.0.0.1", name, "", "")
		e.Port = ln.Addr().(*net.TCPAddr).Port
		_, _ = e.Dial(2 * time.Second)
		if sent := <-got; sent != want {
			t.Errorf("%s announced %q", name, sent)
		}
	}
}

// A real exit's handshake, with nothing trusted but the embedded roots - an
// old phone's worst case. RELAY_PROTON_EXIT="<ip> <port> <name>" runs it.
func TestProtonExitVerifiesLive(t *testing.T) {
	at := strings.Fields(os.Getenv("RELAY_PROTON_EXIT"))
	if len(at) != 3 {
		t.Skip("no exit named")
	}
	s := Server{Addr: at[0], Name: at[2], Provider: "proton", File: "xx-xxx.pv." + at[1] + ".x"}
	took, err := TLSCheck(s, 15*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	t.Logf("answered in %s", took)
}

// onlyWay is a connection that is up: it says what it was asked for, and stops
// the question there, so the test never goes on to the line itself.
type onlyWay struct {
	asked []string
	stop  context.CancelFunc
}

func (w *onlyWay) Open(target string, _ time.Duration) (net.Conn, []byte, error) {
	w.asked = append(w.asked, target)
	w.stop()
	return nil, nil, errors.New("stopped here")
}

// Proton's sign-in is blocked on the lines SABI-VPN is for: connected, it is
// asked through the connection first.
func TestProtonSignInGoesThroughTheTunnel(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	way := &onlyWay{stop: cancel}
	withLive(t, way)
	_, err := NewProtonLogin("a@proton.me", "x").Submit(ctx, "", time.Second)
	if len(way.asked) == 0 || way.asked[0] != "account.proton.me:443" {
		t.Fatalf("asked the tunnel for %v", way.asked)
	}
	if err == nil || !strings.Contains(err.Error(), "through the connection that is up") ||
		strings.Contains(err.Error(), "Firefox VPN account first") {
		t.Fatalf("said %v", err)
	}
}

func TestProtonBlockedSaysWhatToDo(t *testing.T) {
	old := protonFetch
	t.Cleanup(func() { protonFetch = old })
	protonFetch = func(context.Context, string, string, string, map[string]string, []byte,
		time.Duration) (int, http.Header, []byte, error) {
		return 0, nil, nil, errors.New("reset")
	}
	_, err := NewProtonLogin("a@proton.me", "x").Submit(context.Background(), "", time.Second)
	if err == nil || !strings.Contains(err.Error(), "Firefox VPN account first") {
		t.Fatalf("said %v", err)
	}
}
