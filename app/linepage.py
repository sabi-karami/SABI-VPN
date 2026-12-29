"""Firefox's sign-in page on the bare line, before anything is connected.

The page comes from two networks: the document and the account API from
Fastly, and every script and stylesheet - the sign-in form itself - from
cdn.accounts.firefox.com, on Google Cloud. A line whose resolver answers for
the first and lies about, or drops, the second shows an empty page titled
"Mozilla accounts".

So the window gets a loopback proxy whose connections still leave on the line,
but which finds Mozilla's addresses for itself: Windows' resolver first, then
the addresses Mozilla is known to use, then DNS over HTTPS. An address counts
only once it has completed a TLS handshake with a certificate for the name.
mobile/core/linepage.go is the same thing for the phone; keep HOSTS alike.

What this cannot help is a line that filters the name in the handshake or
drops the address itself; only a way out does.
"""

import ipaddress
import json
import queue
import socket
import ssl
import threading
import time
import urllib.request

# Where the page's own hosts were on 2026-12-26.
_FASTLY = ('151.101.1.91', '151.101.65.91')
HOSTS = {
    'accounts.firefox.com': _FASTLY,
    'api.accounts.firefox.com': _FASTLY,
    'profile.accounts.firefox.com': _FASTLY,
    'oauth.accounts.firefox.com': _FASTLY,
    'cdn.accounts.firefox.com': ('34.128.179.33',),
}

HEAD_START = 0.7    # what Windows' resolver gets before the rest are tried
PROBE = 5.0
SEARCH = 9.0
CONNECT = 15.0


def windows_proxy():
    """Whether Windows has a proxy set. The window follows it by itself, and
    someone's own proxy is a better way to Mozilla than the bare line."""
    try:
        import winreg
        with winreg.OpenKey(
                winreg.HKEY_CURRENT_USER, r'Software\Microsoft\Windows'
                r'\CurrentVersion\Internet Settings') as key:
            def value(name):
                try:
                    return winreg.QueryValueEx(key, name)[0]
                except OSError:
                    return None
            return bool((value('ProxyEnable') and value('ProxyServer'))
                        or value('AutoConfigURL'))
    except (ImportError, OSError):
        return False


def by_system(host):
    return [a[4][0] for a in socket.getaddrinfo(
        host, 443, socket.AF_INET, socket.SOCK_STREAM)]


def by_doh(host):
    ask = urllib.request.Request(
        f'https://1.1.1.1/dns-query?name={host}&type=A',
        headers={'Accept': 'application/dns-json'})
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with opener.open(ask, timeout=3) as r:
        got = json.load(r)
    return [a['data'] for a in got.get('Answer') or [] if a.get('type') == 1]


def prove(host, ip):
    """Raises unless the machine at ip is host, by its certificate."""
    with socket.create_connection((ip, 443), PROBE) as s:
        with ssl.create_default_context().wrap_socket(s, server_hostname=host):
            pass


def search(host):
    """An address for host that proved itself, or None."""
    won, tried, lock = queue.Queue(), set(), threading.Lock()
    pending = [2]           # searches and probes still running

    def finished():
        with lock:
            pending[0] -= 1
            last = not pending[0]
        if last:
            won.put(None)

    def probe(ip):
        try:
            prove(host, ip)
            won.put(ip)
        except (OSError, ValueError):
            pass
        finally:
            finished()

    def attempt(ips):
        for ip in ips:
            # 10.10.34.x and friends: the resolver answering for a censor.
            if not ipaddress.ip_address(ip).is_global:
                continue
            with lock:
                if ip in tried:
                    continue
                tried.add(ip)
                pending[0] += 1
            threading.Thread(target=probe, args=(ip,), daemon=True).start()

    def first():
        try:
            attempt(by_system(host))
        except (OSError, ValueError):
            pass
        finally:
            finished()

    def second():
        try:
            time.sleep(HEAD_START)
            attempt(HOSTS[host])
            if won.empty():
                attempt(by_doh(host))
        except (OSError, ValueError):
            pass
        finally:
            finished()

    for way in (first, second):
        threading.Thread(target=way, daemon=True).start()
    try:
        return won.get(timeout=SEARCH)
    except queue.Empty:
        return None


class LinePage:
    """The proxy, on 127.0.0.1, for as long as its process lives."""

    def __init__(self):
        self._found, self._locks = {}, {h: threading.Lock() for h in HOSTS}
        self._srv = socket.create_server(('127.0.0.1', 0), backlog=64)
        self.port = self._srv.getsockname()[1]
        threading.Thread(target=self._accept, daemon=True).start()

    def close(self):
        self._srv.close()

    def address(self, host):
        """The first connection searches; the page's others wait for it."""
        with self._locks[host]:
            if not self._found.get(host):
                self._found[host] = search(host)
            return self._found[host]

    def dial(self, host, port):
        ip = self.address(host) if port == 443 and host in HOSTS else None
        # No address proved itself: by name, as the window would have gone.
        return socket.create_connection((ip or host, port), CONNECT)

    def _accept(self):
        while True:
            try:
                conn, _ = self._srv.accept()
            except OSError:
                return
            threading.Thread(target=self._serve, args=(conn,), daemon=True).start()

    def _serve(self, conn):
        with conn:
            try:
                conn.settimeout(30)
                head = b''
                while b'\r\n\r\n' not in head and len(head) < 65536:
                    got = conn.recv(65536)
                    if not got:
                        return
                    head += got
                method, _, rest = head.partition(b' ')
                target = rest.partition(b' ')[0].decode('latin-1')
                if method != b'CONNECT':
                    # The page is https throughout; plain http here is only
                    # the browser's own errands.
                    conn.sendall(b'HTTP/1.1 502 Bad Gateway\r\n'
                                 b'Content-Length: 0\r\nConnection: close\r\n\r\n')
                    return
                host, _, port = target.rpartition(':')
                try:
                    up = self.dial(host.strip('[]').lower(), int(port))
                except (OSError, ValueError):
                    conn.sendall(b'HTTP/1.1 502 Bad Gateway\r\n'
                                 b'Content-Length: 0\r\nConnection: close\r\n\r\n')
                    return
                with up:
                    conn.sendall(b'HTTP/1.1 200 Connection Established\r\n\r\n')
                    early = head.partition(b'\r\n\r\n')[2]
                    if early:
                        up.sendall(early)
                    conn.settimeout(None)
                    up.settimeout(None)
                    back = threading.Thread(target=_pump, args=(up, conn), daemon=True)
                    back.start()
                    _pump(conn, up)
                    back.join()
            except OSError:
                pass


def _pump(src, dst):
    try:
        while True:
            got = src.recv(65536)
            if not got:
                break
            dst.sendall(got)
    except OSError:
        pass
    for s in (src, dst):
        try:
            s.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass
