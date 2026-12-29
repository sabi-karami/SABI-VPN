//go:build android || linux || darwin

// Carrying the phone's traffic, rather than only finding somewhere to carry
// it to.
//
// sing-box is not here, and that is a decision rather than an omission. Its
// libbox wants a twenty-eight method platform interface implemented in Kotlin
// and again in Swift, a JSON config, a DNS engine and a rule engine - to
// arrive at the same place this file arrives at in three hundred lines,
// because the exit is an HTTPS proxy and a proxy has exactly one verb.
//
// What is borrowed is sing-tun, which is the part that is genuinely hard: a
// TCP/IP stack that turns the packets on a tun device back into connections.
// Everything above it is this repo's own CONNECT.
//
// The shape of it:
//
//	VpnService opens the tun and hands over a file descriptor
//	  -> sing-tun reassembles packets into connections
//	    -> TCP        one CONNECT through the exit, then bytes both ways
//	    -> UDP :53    the query, re-asked as DoH through the same exit
//	    -> UDP other  dropped, and said out loud below
//
// Unless split tunnelling says a connection goes around the exit, in which
// case tunnel_split.go carries it on the phone's own line - UDP included.
package core

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"strconv"
	"sync"
	"sync/atomic"
	"time"

	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/logger"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

// dnsThroughTunnel is where DNS queries are re-asked. Pinned, for the reason
// doh.go gives at length: the resolver's own name is forged on the lines this
// is for. It is reached through the exit, so the answer is the exit's view of
// the internet rather than this phone's.
const dnsThroughTunnel = "https://1.1.1.1/dns-query"

// Tunnel is one way out, carrying everything. See way.go for what a Way is.
type Tunnel struct {
	// The way out, behind a pointer so it can be changed under a running
	// stack. An exit that stops answering is replaced here, not by tearing
	// the interface down and building another: every app on the phone would
	// see its network vanish and come back, and for the seconds in between
	// its traffic would leave by the bare line.
	exit  atomic.Pointer[wayBox]
	stack tun.Stack
	dev   tun.Tun
	leave func() // stops what reads the device: see leavableTun
	dns   *http.Client
	hosts *Hosts
	names *dnsNames

	// What the way out has been doing, counted from the traffic itself.
	health health

	// What is open now, for the log. See flow.go.
	live flows

	// Which connections go around the exit; nil for none. See split.go.
	split atomic.Pointer[Split]

	closeOnce sync.Once
}

// wayBox is a Way that atomic.Pointer can hold - it takes a concrete type,
// and a Way is an interface.
type wayBox struct{ Way }

// way is what is carrying now.
func (t *Tunnel) way() Way { return t.exit.Load().Way }

// open is one connection through whatever is carrying, counted.
func (t *Tunnel) open(target string, timeout time.Duration) (net.Conn, []byte, error) {
	conn, spare, err := t.way().Open(target, timeout)
	t.health.note(err)
	return conn, spare, err
}

// SetWay puts a different way out under the running stack.
//
// Connections already open stay on the way that opened them, and end when it
// does; everything opened from now on goes through w. The count starts again,
// because what the old exit did says nothing about the new one.
func (t *Tunnel) SetWay(w Way) error {
	if w == nil {
		return errors.New("no exit to carry anything to")
	}
	t.exit.Store(&wayBox{w})
	t.health.reset()
	Note(LogInfo, "tunnel", false, "carrying through %s from now on", t.Exit())
	// Idle DoH connections belong to the old way. Left in the pool, the next
	// query would be asked of the exit that was just given up on.
	if tr, ok := t.dns.Transport.(*http.Transport); ok {
		tr.CloseIdleConnections()
	}
	return nil
}

// Health is how many connections in a row the way out has failed, and how
// long ago it last answered one. Cheap: two numbers, nothing sent.
func (t *Tunnel) Health() (fails int, sinceOK time.Duration) {
	return t.health.read()
}

// Way is what is carrying now, for a check that has to go through it.
func (t *Tunnel) Way() Way { return t.way() }

// StartTunnel takes the file descriptor VpnService opened and starts carrying
// traffic through the exit.
//
// The descriptor is taken, not borrowed. sing-tun does not duplicate it and
// closes it when the tunnel ends, so the caller must hand over ownership -
// on Android that means detachFd() rather than fd. Holding it on both sides
// is what Android's fdsan kills the process for:
//
//	fdsan: attempted to close file descriptor 136, expected to be unowned,
//	actually owned by ParcelFileDescriptor
func StartTunnel(fd int, mtu int, exit Way) (started *Tunnel, err error) {
	// A panic here is not theoretical: sing-tun validates some of its options
	// by panicking rather than by returning, and a Go panic inside a JNI
	// library takes the app down with it - no Java stack, no message in the
	// window, just an app that closes. Turning construction-time panics into
	// errors costs nothing and means the phone can say what happened.
	//
	// Only construction. A panic on one of the stack's own goroutines, after
	// this returns, is still fatal and belongs upstream.
	defer func() {
		if r := recover(); r != nil {
			started, err = nil, fmt.Errorf("the tunnel could not be built: %v", r)
		}
	}()

	if exit == nil {
		return nil, errors.New("no exit to carry anything to")
	}
	if mtu <= 0 {
		mtu = TunMTU
	}

	t := &Tunnel{hosts: newHosts(), names: newDNSNames()}
	t.exit.Store(&wayBox{exit})
	t.health.reset()
	t.dns = &http.Client{
		Timeout: 10 * time.Second,
		Transport: &http.Transport{
			// Every DNS query is its own tunnel through the exit, and then
			// its own TLS inside that - which is what a proxied HTTPS request
			// is. The outer handshake announces nothing; the inner one names
			// 1.1.1.1, which is an address and so is not announced either.
			DialContext: func(ctx context.Context, _, addr string) (net.Conn, error) {
				// Through t rather than the exit it started with, so a query
				// asked after the exit was replaced goes out the new one - and
				// counted, because DNS is usually the first thing to notice.
				conn, spare, err := t.open(addr, 10*time.Second)
				if err != nil {
					return nil, err
				}
				if len(spare) > 0 {
					conn.Close()
					return nil, errors.New("the exit spoke before it was asked to")
				}
				return conn, nil
			},
			MaxIdleConnsPerHost: 4,
			IdleConnTimeout:     90 * time.Second,
		},
	}

	opts := tun.Options{
		FileDescriptor: fd,
		MTU:            uint32(mtu),
		Inet4Address:   []netip.Prefix{TunAddress},
		// Android has already routed everything to this interface by the time
		// the descriptor exists. Asking sing-tun to route as well would have
		// it reach for netlink, which the app is not privileged to use.
		AutoRoute: false,
	}
	raw, err := tun.New(opts)
	if err != nil {
		return nil, err
	}
	dev, leave := leavableTun(raw)
	t.dev, t.leave = dev, leave

	stack, err := tun.NewStack("gvisor", tun.StackOptions{
		Context:    context.Background(),
		Tun:        dev,
		TunOptions: opts,
		Handler:    (*handler)(t),
		Logger:     logger.NOP(),

		// Not optional, and not defaulted. A zero UDPTimeout reaches
		// NewUDPNat, which does not return an error for it - it panics, and a
		// Go panic inside a JNI library takes the whole app down with no Java
		// stack to read. Found by watching an app close itself on the phone.
		//
		// The values are sing-box's own. Nothing here carries UDP anyway,
		// beyond DNS which is hijacked before it is routed - so these govern a
		// table that stays close to empty. They still have to be set.
		UDPTimeout:  5 * time.Minute,
		ICMPTimeout: 30 * time.Second,
	})
	if err != nil {
		dev.Close()
		return nil, err
	}
	// gVisor rather than the system stack: the system one wants a raw socket
	// per connection, and an unprivileged Android app does not get those.
	if err := stack.Start(); err != nil {
		dev.Close()
		return nil, err
	}
	t.stack = stack
	Note(LogInfo, "tunnel", false, "up, through %s, MTU %d", t.Exit(), mtu)
	return t, nil
}

// OpenText is the connections open now, for the end of a log.
func (t *Tunnel) OpenText() string { return t.live.Text() }

// HostsJSON is what went where, in the shape the log sheet reads.
func (t *Tunnel) HostsJSON() string { return t.hosts.JSON() }

// Exit is the address traffic is currently leaving by, for a status line.
func (t *Tunnel) Exit() string {
	switch w := t.way().(type) {
	case nil:
		return ""
	case *Exit:
		return w.Addr
	case *TunnelServer:
		return w.Domain
	case *ShadowsocksServer:
		return w.Host
	}
	return ""
}

func (t *Tunnel) Close() error {
	var err error
	t.closeOnce.Do(func() {
		if t.leave != nil {
			t.leave()
		}
		if t.stack != nil {
			err = t.stack.Close()
		}
		if t.dev != nil {
			t.dev.Close()
		}
		if tr, ok := t.dns.Transport.(*http.Transport); ok {
			tr.CloseIdleConnections()
		}
	})
	return err
}

// handler is the Tunnel wearing sing-tun's interface. A distinct type so that
// the four methods the stack calls are not mixed in with the six a caller
// does - they run on different goroutines and answer to different owners.
type handler Tunnel

// JudgeFlow decides, per flow, before anything is dialled.
//
// The UDP answer is the honest one and it is worth saying plainly rather than
// discovering later: CONNECT carries a stream, so there is no UDP through
// this exit and there never will be. DNS is the exception because it can be
// re-asked over HTTPS, which is a stream. Everything else UDP is dropped, and
// almost everything copes - QUIC falls back to TCP when it gets nothing, and
// that fallback is what makes the web work here at all.
//
// Split tunnelling is the one way a UDP flow is let through: one that goes
// around the exit has nothing stopping it, and NewPacketConnectionEx carries
// it on the phone's own line.
func (h *handler) JudgeFlow(network uint8, source netip.AddrPort, destination netip.AddrPort, _ []byte) tun.FlowVerdict {
	if destination.Port() == 53 {
		return tun.FlowVerdict{Action: tun.ActionHijackDNS}
	}
	if network == ipProtoUDP {
		if s := (*Tunnel)(h).Split(); s != nil && h.udpGoesStraight(s, source, destination) {
			// WebRTC leak protection: a browser's UDP straight out is how a
			// page's STUN server learns this line's own address.
			if s.GuardsAll() || (s.Guards() && s.Guarded(ownerOf(ipProtoUDP, source.String(), destination.String()))) {
				h.droppedUDP(destination, "leak protection")
				return tun.FlowVerdict{Action: tun.ActionDrop}
			}
			return tun.FlowVerdict{Action: tun.ActionAccept}
		}
		h.droppedUDP(destination, "an exit carries no UDP")
		return tun.FlowVerdict{Action: tun.ActionDrop}
	}
	return tun.FlowVerdict{Action: tun.ActionAccept}
}

// droppedUDP says in the log what an app wanted UDP for. The port and the name
// are all it says, so an app that keeps trying is one line with a count.
func (h *handler) droppedUDP(to netip.AddrPort, why string) {
	name := h.names.Name(to.Addr().Unmap())
	if name == "" {
		name = to.Addr().String()
	}
	Note(LogDetail, "udp", true, "%s:%d dropped, %s", name, to.Port(), why)
}

// What the stack means by "network" here is the IP protocol number - 6 and
// 17 - and not sing's "tcp"/"udp" strings. sing-tun calls this with
// uint8(header.TCPProtocolNumber) and uint8(header.UDPProtocolNumber).
//
// Worth a name, because the mistake it replaces compiled and read correctly.
// N.NetworkUDP is the string "udp", so N.NetworkUDP[0] is the character 'u',
// 117, which is a number no protocol is - and the test against it was never
// once true. Every UDP flow the comment above says is dropped was quietly
// accepted instead, dialled as though it were a stream, and closed a layer
// further in when CONNECT would not carry it. What a person saw was the
// same. Where it happened, and how long it took to happen, was not.
//
// Left untyped, because the two places that want them want different types:
// JudgeFlow compares against a uint8 and whoOpened takes an int.
const (
	ipProtoTCP = 6
	ipProtoUDP = 17
)

// label is what to call this destination in the list.
//
// The name it was looked up under if this app answered that lookup, and the
// address otherwise - which is what an application that dialled an address
// directly, or resolved it before the tunnel came up, deserves to be shown
// as. Never a guess: an unlabelled row is a fact, and a mislabelled one is
// not.
func (h *handler) label(destination M.Socksaddr) string {
	if !destination.IsIP() {
		// Already a name. Nothing on this path produces one today, but a
		// caller that did should not have it thrown away.
		return destination.String()
	}
	name := h.names.Name(destination.Addr.Unmap())
	if name == "" {
		return ""
	}
	// With the port, because the address had one and a row that lost it
	// would merge a site with its own API on a different port.
	return net.JoinHostPort(name, strconv.Itoa(int(destination.Port)))
}

// NewConnectionEx is one TCP connection from an app on the phone.
func (h *handler) NewConnectionEx(ctx context.Context, conn net.Conn, source M.Socksaddr, destination M.Socksaddr, onClose N.CloseHandlerFunc) {
	go func() {
		err := h.carry(ctx, conn, source, destination)
		conn.Close()
		if onClose != nil {
			onClose(err)
		}
	}()
}

func (h *handler) carry(ctx context.Context, conn net.Conn, source, destination M.Socksaddr) error {
	// Counted before the dial, so a destination that refuses still appears in
	// the list. "It tried and failed" is the answer somebody opens that sheet
	// looking for at least as often as "it worked".
	// The five-tuple the platform needs to name the owner. Asked once per
	// connection, before the dial, because after it the source port may
	// already be gone from the kernel's table.
	//
	// Nothing but TCP reaches here, because JudgeFlow drops UDP and hijacks
	// DNS before either gets this far - so the protocol to look the owner up
	// under is a constant, and it is named rather than written as 6.
	label := h.label(destination)
	app := whoOpened(ipProtoTCP, source.String(), destination.String())
	row := h.hosts.opened(destination.String(), label, app)
	seen := newFlow(destination.String(), label, app)

	// Around the exit or through it, decided before either is dialled. The
	// decision may have read the client's first message to find a name;
	// if so, that message is held here and sent on below instead of being
	// read again.
	var (
		straight bool
		held     []byte
		peeked   bool
	)
	if s := (*Tunnel)(h).Split(); s != nil {
		var sni string
		name := ""
		if destination.IsIP() {
			name = h.names.Name(destination.Addr.Unmap())
		} else {
			name = destination.AddrString()
		}
		straight, held, sni = h.goesStraight(conn, s, source, destination, name)
		peeked = held != nil
		if sni != "" {
			sni = net.JoinHostPort(sni, strconv.Itoa(int(destination.Port)))
			h.hosts.rename(destination.String(), sni)
			seen.called(sni)
		}
	}
	if straight {
		seen.way = "line"
	}

	var (
		upstream net.Conn
		spare    []byte
		err      error
	)
	if straight {
		// Not counted towards the exit's health: the exit had no part in it,
		// and a site that refuses this line says nothing about the exit.
		upstream, err = dialStraight(ctx, destination.String(), 15*time.Second)
		if err == nil {
			h.hosts.straight(row)
		}
	} else {
		upstream, spare, err = (*Tunnel)(h).open(destination.String(), 15*time.Second)
	}
	if err != nil {
		h.hosts.closed(row)
		seen.failed(err)
		return err
	}
	defer upstream.Close()
	seen.opened = time.Since(seen.began)
	h.live.add(seen)
	defer h.live.drop(seen)

	// Anything the exit sent behind its 200 belongs to this connection. It
	// has never been seen from these exits, but dropping it silently would be
	// a corruption that only shows up as a page that half loads.
	if len(spare) > 0 {
		if _, err := conn.Write(spare); err != nil {
			h.hosts.closed(row)
			return err
		}
		h.hosts.moved(row, 0, int64(len(spare)))
		seen.got(len(spare))
	}

	// Counted as the bytes pass, through a writer that adds each chunk to
	// the row - so the meter moves during a download, not after it.
	toExit := counted{w: upstream, h: h.hosts, row: row, flow: seen}
	toApp := counted{w: conn, h: h.hosts, row: row, down: true, flow: seen}
	type ending struct {
		by  string
		err error
	}
	done := make(chan ending, 2)
	go func() {
		// The first thing a client sends is where its name is, if it has
		// one. Read once, before the copying starts, and then handed on
		// unchanged - so the peek costs one small read and nothing after it.
		//
		// Only the client-to-exit direction, and only the first message.
		// Everything else goes straight through io.Copy as before.
		//
		// Already read, when split tunnelling needed the name to decide:
		// sent on as it is, and not looked for twice.
		if peeked {
			if _, werr := toExit.Write(held); werr != nil {
				done <- ending{"the exit", werr}
				return
			}
		} else if first, err := firstBytes(conn); err == nil && len(first) > 0 {
			if name := sniFrom(first); name != "" {
				name = net.JoinHostPort(name, strconv.Itoa(int(destination.Port)))
				h.hosts.rename(destination.String(), name)
				seen.called(name)
			}
			if _, werr := toExit.Write(first); werr != nil {
				done <- ending{"the exit", werr}
				return
			}
		}
		_, err := io.Copy(toExit, conn)
		done <- ending{"the app", err}
	}()
	go func() { _, err := io.Copy(toApp, upstream); done <- ending{"the far end", err} }()

	// Both halves finish before the row is marked closed, so it is never
	// shown as idle while one copier is still adding to it. Closing upstream
	// is what ends the other copy, so waiting for it is bounded: one read
	// that is already failing.
	var first ending
	select {
	case first = <-done:
	case <-ctx.Done():
		first = ending{"the tunnel", ctx.Err()}
	}
	seen.ended(first.by, first.err)
	upstream.Close()
	conn.Close()
	<-done

	h.hosts.closed(row)
	return first.err
}

// NewPacketConnectionEx is UDP that got past JudgeFlow: only ever a flow
// split tunnelling sends around the exit, carried on the phone's own line.
// Anything else - which JudgeFlow should not have let by - is closed rather
// than left hanging, so an app that tries gets an answer.
func (h *handler) NewPacketConnectionEx(ctx context.Context, conn N.PacketConn, _ M.Socksaddr, _ M.Socksaddr, onClose N.CloseHandlerFunc) {
	if (*Tunnel)(h).Split() == nil {
		conn.Close()
		if onClose != nil {
			onClose(errors.New("this exit is an HTTPS proxy, and CONNECT carries no UDP"))
		}
		return
	}
	go func() {
		err := carryUDP(ctx, conn)
		conn.Close()
		if onClose != nil {
			onClose(err)
		}
	}()
}

// NewDNSPacket re-asks one DNS query over HTTPS, through the exit.
//
// The wire format is passed straight through - RFC 8484 POST takes the same
// bytes the phone put on the wire and gives back the same bytes it expects,
// so nothing here has to know what a DNS record is.
func (h *handler) NewDNSPacket(payload []byte, _ M.Socksaddr, destination M.Socksaddr, writer N.PacketWriter) {
	query := make([]byte, len(payload))
	copy(query, payload)

	go func() {
		began := time.Now()
		asked := fmt.Sprintf("%s (type %d)", questionName(query), questionType(query))
		answer, err := h.askDNSFor(query)
		if err != nil || len(answer) == 0 {
			// Nothing written. The phone's resolver retries and then gives
			// up, which is the same thing it does for a dropped packet -
			// and inventing a SERVFAIL here would have applications cache
			// the failure.
			//
			// Said out loud all the same. Silence towards the phone is
			// right; silence everywhere is how "no name resolves, but every
			// address does" becomes an afternoon. From outside, a resolver
			// that answered nothing and a packet that never arrived look
			// identical, and this is the only place that knows which of the
			// two it was.
			if err != nil {
				Note(LogWarn, "dns", true, "%s not answered in %s: %v", asked, lasted(time.Since(began)), err)
			} else {
				Note(LogWarn, "dns", true, "%s: an empty answer", asked)
			}
			return
		}
		// Read on the way past, not on the way in: an answer is what maps a
		// name to an address, and this is the only place on the phone that
		// sees both halves.
		h.names.learn(answer)
		Note(LogDetail, "dns", true, "%s: code %d, %v", asked, answerCode(answer), answerAddrs(answer))
		if err := writePacket(writer, answer, destination); err != nil {
			Note(LogWarn, "dns", true, "%s: the answer did not reach the app: %v", asked, err)
		}
	}()
}

func (h *handler) askDNS(query []byte) ([]byte, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, dnsThroughTunnel,
		bytesReader(query))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/dns-message")
	req.Header.Set("Accept", "application/dns-message")

	resp, err := h.dns.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, errors.New("the resolver answered " + resp.Status)
	}
	// A DNS answer over UDP cannot exceed 64k, and one that claims to is not
	// an answer this is going to write back onto a tun.
	return io.ReadAll(io.LimitReader(resp.Body, 65535))
}
