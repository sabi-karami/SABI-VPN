package core

import (
	"bufio"
	"bytes"
	"context"
	"crypto/tls"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"strings"
	"time"
)

// Diagnose opens the sites people say do not open, one step at a time, and
// writes into the log which step it was that failed. Through the exit as the
// tunnel uses it, but not through the tunnel: a site that opens here and not in
// its app has its trouble between the app and the exit.
//
// One connection at a time. An account asked from too many at once is turned
// away on all of them.
func Diagnose(ctx context.Context, w Way) {
	say := func(level LogLevel, format string, args ...any) { Note(level, "check", true, format, args...) }
	if e, ok := w.(*Exit); ok {
		say(LogInfo, "checking sites through %s [%s:%d]", e.Name, e.Addr, e.Port)
	} else {
		say(LogInfo, "checking sites through your own server")
	}
	bad := 0
	for _, host := range []string{"www.google.com", "www.instagram.com", "i.instagram.com",
		"static.cdninstagram.com", "x.com", "api.x.com", "abs.twimg.com"} {
		if ctx.Err() != nil {
			return
		}
		if !checkSite(w, host, say) {
			bad++
		}
	}
	for _, n := range []int{8 << 10, 64 << 10, 256 << 10} {
		if ctx.Err() != nil {
			return
		}
		if !checkUpload(w, n, "", say) {
			bad++
			break
		}
	}
	// Whether this exit's name may be said, or has to be, depends on the line:
	// on some an upload never finishes without it, on others a handshake with
	// it is cut. So both are tried, where there is a choice.
	if e, ok := w.(*Exit); ok && strings.HasSuffix(strings.ToLower(e.Name), windscribeSuffix) && ctx.Err() == nil {
		other := *e
		other.Named = !e.Named
		how := " with the server's name said"
		if !other.Named {
			how = " without the server's name"
		}
		checkUpload(&other, 64<<10, how, say)
	}
	if bad == 0 {
		say(LogInfo, "check done: everything opened")
	} else {
		say(LogWarn, "check done: %d did not work", bad)
	}
}

const windscribeSuffix = ".totallyacdn.com"

type sayer func(level LogLevel, format string, args ...any)

func checkUpload(w Way, n int, how string, say sayer) bool {
	began := time.Now()
	rate, err := UploadRate(w, n, 12*time.Second)
	if err != nil {
		var u *url.Error
		if errors.As(err, &u) {
			err = u.Err
		}
		say(LogWarn, "upload of %s%s to speed.cloudflare.com, asked for by name, FAILED after %s: %v", size(int64(n)), how, lasted(time.Since(began)), err)
		return false
	}
	say(LogInfo, "upload of %s%s took %s, %s/s", size(int64(n)), how, lasted(time.Since(began)), size(int64(rate)))
	return true
}

func checkSite(w Way, host string, say sayer) bool {
	began := time.Now()
	ips, err := lookupVia(w, host)
	if err != nil {
		say(LogWarn, "%s: the lookup FAILED after %s: %v", host, lasted(time.Since(began)), err)
		return false
	}
	looked := time.Since(began)
	out, err := openSite(w, host, net.JoinHostPort(ips[0].String(), "443"))
	if err == nil {
		say(LogInfo, "%s [%s]: lookup %s, %s", host, ips[0], lasted(looked), out)
		return true
	}
	say(LogWarn, "%s [%s]: lookup %s, %s FAILED: %v", host, ips[0], lasted(looked), out, err)
	// By name the exit looks it up itself, and may go somewhere else.
	if out, err := openSite(w, host, host+":443"); err == nil {
		say(LogWarn, "%s asked for by name works: %s", host, out)
	} else {
		say(LogWarn, "%s asked for by name: %s FAILED too: %v", host, out, err)
	}
	return false
}

// openSite is what a browser does first: a connection, TLS with the hello an
// app of today sends - too long for one packet - and one page. What it
// returns says how far it got.
func openSite(w Way, host, target string) (string, error) {
	began := time.Now()
	conn, spare, err := w.Open(target, 12*time.Second)
	if err != nil {
		return "connect", err
	}
	defer conn.Close()
	if len(spare) > 0 {
		return "connect", errors.New("the exit spoke before it was asked to")
	}
	said := "connect " + lasted(time.Since(began))
	_ = conn.SetDeadline(time.Now().Add(12 * time.Second))

	began = time.Now()
	t := tls.Client(conn, &tls.Config{ServerName: host, NextProtos: []string{"http/1.1"}, RootCAs: exitRoots()})
	if err := t.Handshake(); err != nil {
		return said + ", TLS", err
	}
	said += ", TLS " + lasted(time.Since(began))

	began = time.Now()
	// About as long as an app's own request, cookies and all.
	_, err = io.WriteString(t, "GET / HTTP/1.1\r\nHost: "+host+"\r\nAccept: */*\r\n"+
		"User-Agent: Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Mobile Safari/537.36\r\n"+
		"X-Pad: "+strings.Repeat("a", 3000)+"\r\nConnection: close\r\n\r\n")
	if err != nil {
		return said + ", request", err
	}
	resp, err := http.ReadResponse(bufio.NewReader(t), nil)
	if err != nil {
		return said + ", answer", err
	}
	defer resp.Body.Close()
	n, err := io.Copy(io.Discard, io.LimitReader(resp.Body, 512<<10))
	said += fmt.Sprintf(", page %d, %s in %s", resp.StatusCode, size(n), lasted(time.Since(began)))
	if err != nil && !errors.Is(err, io.ErrUnexpectedEOF) {
		return said, err
	}
	return said, nil
}

// lookupVia asks for a name's IPv4 addresses the way the tunnel does for the
// phone: over HTTPS, through the exit.
func lookupVia(w Way, host string) ([]netip.Addr, error) {
	client := &http.Client{Timeout: 10 * time.Second, Transport: &http.Transport{
		DisableKeepAlives: true,
		DialContext: func(_ context.Context, _, addr string) (net.Conn, error) {
			conn, _, err := w.Open(addr, 10*time.Second)
			return conn, err
		},
	}}
	resp, err := client.Post(resolverURL, "application/dns-message", bytes.NewReader(question(host)))
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(io.LimitReader(resp.Body, 65535))
	if err != nil {
		return nil, err
	}
	if resp.StatusCode != http.StatusOK {
		return nil, errors.New("the resolver answered " + resp.Status)
	}
	ips := answerAddrs(b)
	if len(ips) == 0 {
		return nil, fmt.Errorf("no address in the answer (code %d)", answerCode(b))
	}
	return ips, nil
}

const resolverURL = "https://1.1.1.1/dns-query"

// question is one DNS query for a name's IPv4 addresses.
func question(host string) []byte {
	q := []byte{0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0}
	for _, label := range strings.Split(host, ".") {
		q = append(append(q, byte(len(label))), label...)
	}
	return append(q, 0, 0, 1, 0, 1)
}

// answerCode is a DNS answer's own verdict: 0 is fine, 2 a resolver that
// failed, 3 a name there is not.
func answerCode(msg []byte) int {
	if len(msg) < 4 {
		return -1
	}
	return int(msg[3] & 0x0F)
}

// questionType is what a query or its answer asks for: 1 for IPv4, 28 for
// IPv6, 65 for the HTTPS record browsers ask for as well.
func questionType(msg []byte) int {
	if len(msg) < 12 {
		return 0
	}
	_, pos, ok := readName(msg, 12)
	if !ok || pos+2 > len(msg) {
		return 0
	}
	return int(binary.BigEndian.Uint16(msg[pos:]))
}

// answerAddrs is every address in a DNS answer.
func answerAddrs(msg []byte) []netip.Addr {
	if len(msg) < 12 {
		return nil
	}
	pos, ok := 12, true
	for i := int(binary.BigEndian.Uint16(msg[4:])); i > 0; i-- {
		if _, pos, ok = readName(msg, pos); !ok {
			return nil
		}
		pos += 4
	}
	var out []netip.Addr
	for i := int(binary.BigEndian.Uint16(msg[6:])); i > 0; i-- {
		if _, pos, ok = readName(msg, pos); !ok || pos+10 > len(msg) {
			return out
		}
		kind := binary.BigEndian.Uint16(msg[pos:])
		n := int(binary.BigEndian.Uint16(msg[pos+8:]))
		pos += 10
		if pos+n > len(msg) {
			return out
		}
		if (kind == 1 && n == 4) || (kind == 28 && n == 16) {
			if ip, ok := netip.AddrFromSlice(msg[pos : pos+n]); ok {
				out = append(out, ip)
			}
		}
		pos += n
	}
	return out
}
