#!/usr/bin/python3 -I
"""The part of SABI-VPN that runs as root on Linux, and nothing else does.

Installed as /usr/lib/sabi-vpn/sabi-vpn-root and started through pkexec, which asks
for the password and says who asked in PKEXEC_UID. It does what the elevated
PowerShell script does on Windows (tun.WRAPPER), by the same files in the
same folder, so the window's side of it is the same code:

  up        read {"dir", "config", "watch", "ui", "exits"} on stdin, bring the
            adapter up, and stay behind to look after it
  release   lift the kill switch's block
  reset     the same, and clear away anything an adapter left behind
  ufw-add / ufw-remove PORT      Share on Wi-Fi, where ufw is on

sing-box does not run as root. It runs as the person who asked, with the two
capabilities an adapter needs, so whatever configuration it is handed can do
no more to files than they could. Their files are touched with their rights
too: this process takes root's only around the commands that need it (class
Root). Nothing from the request reaches a shell or names a program to run.
"""

import contextlib
import ctypes
import fcntl
import ipaddress
import json
import os
import pwd
import signal
import subprocess
import sys
import time

BOX = '/usr/lib/sabi-vpn/sing-box'
RUN = '/run/sabi-vpn'
HELD = RUN + '/held'
LOCK = RUN + '/lock'
NIC = 'SabiVpnTun'
ADAPTER_DNS = '198.18.0.2'
TABLE = 2122
RULES = range(9080, 9116)               # ours from 9080, sing-box's from 9100
NFT_TABLE = 'relay_hold'
STARTUP_SECONDS = 25
ENV = {'PATH': '/usr/sbin:/usr/bin:/sbin:/bin', 'LANG': 'C.UTF-8'}

NET_CAPS = 12, 13                       # CAP_NET_ADMIN, CAP_NET_RAW
PR_SET_KEEPCAPS, PR_SET_NO_NEW_PRIVS = 8, 38
PR_CAP_AMBIENT, PR_CAP_AMBIENT_RAISE = 47, 2

LAN4 = ('10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16', '169.254.0.0/16',
        '224.0.0.0/4', '255.255.255.255')


class Asker:
    """Who asked, from pkexec - never from the request."""

    def __init__(self):
        uid = int(os.environ.get('PKEXEC_UID') or 0)
        if uid <= 0:
            raise SystemExit('sabi-vpn-root is started by SABI-VPN, through pkexec')
        who = pwd.getpwuid(uid)
        self.uid, self.gid, self.name = who.pw_uid, who.pw_gid, who.pw_name
        self.home = who.pw_dir
        os.initgroups(self.name, self.gid)

    def become(self):
        os.setegid(self.gid)
        os.seteuid(self.uid)


class Root:
    """Root's rights for as long as the block lasts."""

    def __init__(self, asker):
        self.asker = asker

    def __enter__(self):
        os.seteuid(0)
        os.setegid(0)

    def __exit__(self, *_):
        self.asker.become()


def run(argv, text=None, timeout=20):
    """A command as root: (exit code, what it said)."""
    try:
        done = subprocess.run(argv, input=text, capture_output=True, text=True,
                              timeout=timeout, env=ENV, cwd='/')
        return done.returncode, (done.stdout + done.stderr).strip()
    except (OSError, subprocess.SubprocessError) as e:
        return 1, str(e)


# -- the kill switch's block -------------------------------------------------

def hold_rules(exits=()):
    """The nftables text of the block: everything out is dropped but the
    loopback, the adapter, the local network without its DNS, and TCP to the
    exits - which is what a reconnect needs. Replaces any block there."""
    good = []
    for value in exits:
        try:
            addr = ipaddress.ip_address(str(value))
        except ValueError:
            continue
        if addr.version == 4 and addr.is_global and str(addr) not in good:
            good.append(str(addr))
    lines = [f'table inet {NFT_TABLE} {{}}',
             f'delete table inet {NFT_TABLE}',
             f'table inet {NFT_TABLE} {{',
             '  chain out {',
             '    type filter hook output priority 0; policy drop;',
             '    oifname "lo" accept',
             f'    oifname "{NIC}" accept',
             '    udp dport 53 drop',
             '    tcp dport 53 drop',
             f'    ip daddr {{ {", ".join(LAN4)} }} accept',
             '    ip6 daddr { fe80::/10, ff00::/8 } accept']
    if good:
        lines.append(f'    ip daddr {{ {", ".join(good[:4000])} }} '
                     'meta l4proto tcp accept')
    return '\n'.join(lines + ['  }', '}', ''])


def hold(exits):
    code, said = run(['nft', '-f', '-'], hold_rules(exits))
    if code:
        return f'the firewall would not hold traffic ({said[:160]})'
    with open(HELD, 'w', encoding='ascii') as f:
        f.write('held\n')
    os.chmod(HELD, 0o644)
    return ''


def release():
    there = run(['nft', 'list', 'table', 'inet', NFT_TABLE])[0] == 0
    if there:
        code, said = run(['nft', 'delete', 'table', 'inet', NFT_TABLE])
        if code:
            return f'the block could not be lifted ({said[:160]})'
    with contextlib.suppress(FileNotFoundError):
        os.remove(HELD)
    return ''


# -- the local network, round the adapter -------------------------------------

def lan_rules():
    """The local network keeps its own way while the adapter is up; only
    lookups sent to it go into the adapter, or the router would be told every
    site. Asked before sing-box's rules, which take everything: without these
    the answers to whoever connects to this PC from the same network - Remote
    Desktop, SSH, a shared folder - went into the adapter and nowhere."""
    out = []
    for net in LAN4[:3]:
        for kind in ('udp', 'tcp'):
            out.append(['ip', '-4', 'rule', 'add', 'priority', '9080', 'to',
                        net, 'ipproto', kind, 'dport', '53', 'lookup',
                        str(TABLE)])
        out.append(['ip', '-4', 'rule', 'add', 'priority', '9081', 'to', net,
                    'lookup', 'main'])
    return out


# -- what an adapter leaves --------------------------------------------------

def leftover_boxes():
    """Our own sing-box processes: this program file, started on a
    configuration in our run folder. Any other sing-box is left alone."""
    found = []
    for name in os.listdir('/proc'):
        if not name.isdigit():
            continue
        try:
            exe = os.readlink(f'/proc/{name}/exe').removesuffix(' (deleted)')
            with open(f'/proc/{name}/cmdline', 'rb') as f:
                line = f.read()
        except OSError:
            continue
        if exe == BOX and RUN.encode() in line:
            found.append(int(name))
    return found


def sweep_routes():
    """Rules and routes sing-box did not take back - it does unless it was
    killed. Left there, the machine would go on looking in an empty table."""
    for family in ('-4', '-6'):
        said = run(['ip', family, 'rule', 'show'])[1]
        for line in said.splitlines():
            head = line.split(':', 1)[0].strip()
            if head.isdigit() and int(head) in RULES:
                run(['ip', family, 'rule', 'del', 'priority', head])
        run(['ip', family, 'route', 'flush', 'table', str(TABLE)])


def end_leftovers():
    pids = leftover_boxes()
    for pid in pids:
        with contextlib.suppress(OSError):
            os.kill(pid, signal.SIGKILL)
    if pids:
        time.sleep(0.5)
    if os.path.exists(f'/sys/class/net/{NIC}'):
        run(['ip', 'link', 'del', NIC])
    sweep_routes()


# -- sing-box ----------------------------------------------------------------

class _CapHeader(ctypes.Structure):
    _fields_ = [('version', ctypes.c_uint32), ('pid', ctypes.c_int)]


class _CapData(ctypes.Structure):
    _fields_ = [('effective', ctypes.c_uint32), ('permitted', ctypes.c_uint32),
                ('inheritable', ctypes.c_uint32)]


def drop_to(asker):
    """Become them for good, keeping the two network capabilities across the
    exec that follows. Raises rather than go on with more than that."""
    libc = ctypes.CDLL(None, use_errno=True)

    def prctl(*args):
        full = [ctypes.c_ulong(a) for a in (*args[1:], 0, 0, 0, 0)][:4]
        if libc.prctl(ctypes.c_int(args[0]), *full) != 0:
            raise OSError(ctypes.get_errno(), f'prctl {args[0]}')

    prctl(PR_SET_KEEPCAPS, 1)
    os.initgroups(asker.name, asker.gid)
    os.setresgid(asker.gid, asker.gid, asker.gid)
    os.setresuid(asker.uid, asker.uid, asker.uid)
    bits = sum(1 << cap for cap in NET_CAPS)
    head = _CapHeader(0x20080522, 0)
    data = (_CapData * 2)(_CapData(bits, bits, bits), _CapData(0, 0, 0))
    if libc.capset(ctypes.byref(head), data) != 0:
        raise OSError(ctypes.get_errno(), 'capset')
    for cap in NET_CAPS:
        prctl(PR_CAP_AMBIENT, PR_CAP_AMBIENT_RAISE, cap)
    prctl(PR_SET_NO_NEW_PRIVS, 1)


def start_box(asker, config_path, work, out, err):
    """sing-box as them. Its PATH is empty on purpose: it would run resolvectl
    itself, which as an ordinary user asks for a password."""
    with Root(asker):
        pid = os.fork()
        if pid:
            return pid
        try:
            os.setsid()
            asker.become()
            flags = os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW
            for path, fd in ((out, 1), (err, 2)):
                opened = os.open(path, flags, 0o600)
                os.dup2(opened, fd)
                os.close(opened)
            os.seteuid(0)
            drop_to(asker)
            os.chdir('/')
            for sig in (signal.SIGTERM, signal.SIGINT):
                signal.signal(sig, signal.SIG_DFL)
            os.execve(BOX, ['sing-box', 'run', '-c', config_path, '-D', work],
                      {'PATH': '/nonexistent', 'HOME': asker.home,
                       'LANG': 'C.UTF-8'})
        except BaseException as e:
            try:
                os.write(2, f'could not start sing-box: {e}\n'.encode())
            finally:
                os._exit(127)


def alive(pid):
    """Running, and not merely waiting to be collected."""
    try:
        with open(f'/proc/{int(pid)}/stat', encoding='ascii',
                  errors='replace') as f:
            return f.read().rpartition(')')[2].split()[0] not in 'ZX'
    except (OSError, ValueError, IndexError):
        return False


class Watch:
    """One adapter, from sing-box starting to everything put back."""

    def __init__(self, asker, request):
        self.asker = asker
        self.dir = str(request['dir'])
        if not os.path.isabs(self.dir) or not os.path.isdir(self.dir):
            raise ValueError('no such folder')
        self.config = dict(request['config'])
        self.watch = int(request.get('watch') or 0)
        self.ui = int(request.get('ui') or 0)
        self.exits = [str(e) for e in request.get('exits') or ()][:4000]
        self.asked, self.box, self.code = False, 0, None

    def path(self, name):
        return os.path.join(self.dir, name)

    def there(self, name):
        return os.path.exists(self.path(name))

    def say(self, name, text):
        with contextlib.suppress(OSError):
            with open(self.path(name), 'w', encoding='utf-8') as f:
                f.write(text)

    def forget(self, *names):
        for name in names:
            with contextlib.suppress(OSError):
                os.remove(self.path(name))

    def box_lives(self):
        if self.code is None:
            try:
                pid, status = os.waitpid(self.box, os.WNOHANG)
            except ChildProcessError:
                pid, status = self.box, 0
            if pid:
                self.code = os.waitstatus_to_exitcode(status)
        return self.code is None

    def carries(self, since):
        """Whether the adapter is there and a public address goes into it.
        The route is the real answer; three seconds of an adapter with
        sing-box still running stands in where it cannot be read."""
        if not os.path.exists(f'/sys/class/net/{NIC}'):
            return False
        with Root(self.asker):
            said = run(['ip', '-4', 'route', 'get', '1.1.1.1'])[1]
        return f'dev {NIC}' in said or time.monotonic() - since > 3

    def point_dns(self):
        """systemd-resolved asks the adapter for every name. It forgets this
        by itself when the adapter goes."""
        with Root(self.asker):
            if run(['systemctl', 'is-active', '--quiet',
                    'systemd-resolved'])[0]:
                return
            for args in (('dns', NIC, ADAPTER_DNS), ('domain', NIC, '~.'),
                         ('default-route', NIC, 'yes'), ('dnssec', NIC, 'no'),
                         ('dnsovertls', NIC, 'no'), ('llmnr', NIC, 'no'),
                         ('mdns', NIC, 'no')):
                run(['resolvectl', *args])
            run(['resolvectl', 'flush-caches'])

    def stop_box(self):
        how = 'asked'
        for sig, wait in ((signal.SIGTERM, 3.0), (signal.SIGKILL, 5.0)):
            if not self.box_lives():
                break
            how = 'forced' if sig == signal.SIGKILL else 'asked'
            with contextlib.suppress(OSError):
                os.kill(self.box, sig)
            end = time.monotonic() + wait
            while self.box_lives() and time.monotonic() < end:
                time.sleep(0.05)
        self.say('stopped-how', how)

    def run(self, config_path, work):
        with Root(self.asker):
            for argv in lan_rules():
                code, said = run(argv)
                if code:
                    raise RuntimeError(f'the local network could not be kept '
                                       f'reachable ({said[:160]})')
        self.box = start_box(self.asker, config_path, work,
                             self.path('sing-box.out'),
                             self.path('sing-box.err'))
        self.say('sing-box.pid', str(self.box))
        began = time.monotonic()
        nic_since, up, why = None, False, ''
        while self.box_lives():
            if self.asked or self.there('stop'):
                self.asked = True
                break
            if self.there('watch'):
                try:
                    with open(self.path('watch'), encoding='ascii') as f:
                        self.watch = int(f.read(32).strip() or 0)
                except (OSError, ValueError):
                    pass
                self.forget('watch', 'held')
            if self.watch and not alive(self.watch):
                if not self.there('hold'):
                    why = 'the connection it was carrying ended'
                    break
                if not self.there('held'):
                    gone = '' if not self.ui or alive(self.ui) else ', no window'
                    self.say('held', f'the connection ended{gone}')
            if not up:
                if os.path.exists(f'/sys/class/net/{NIC}'):
                    nic_since = nic_since or time.monotonic()
                if nic_since and self.carries(nic_since):
                    self.point_dns()
                    with Root(self.asker):
                        release()
                    up = True
                    self.say('ready', 'ready')
                elif time.monotonic() - began > STARTUP_SECONDS:
                    why = 'the adapter did not appear in time'
                    break
            time.sleep(0.2)
        else:
            why = f'sing-box stopped by itself (exit {self.code})'
            if up and self.there('hold') and not self.there('stop'):
                with Root(self.asker):
                    said = hold(self.exits)
                if said:
                    why += '; ' + said
        self.stop_box()
        if why and not self.asked:
            self.say('failed', why)

    def finish(self):
        with Root(self.asker):
            end_leftovers()
        self.forget('sing-box.pid', 'held')
        self.say('done', 'done')


def take_turn(asker):
    """One helper at a time. One still finishing is waited for, then asked."""
    with Root(asker):
        fd = os.open(LOCK, os.O_RDWR | os.O_CREAT | os.O_CLOEXEC, 0o600)
        for turn in range(150):
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except OSError:
                if turn == 30:
                    old = os.pread(fd, 32, 0).strip()
                    if old.isdigit():
                        os.kill(int(old), signal.SIGTERM)
                time.sleep(0.1)
        else:
            raise RuntimeError('another adapter is still being taken down')
        os.ftruncate(fd, 0)
        os.pwrite(fd, str(os.getpid()).encode(), 0)
    return fd


def up(asker):
    request = json.loads(sys.stdin.buffer.read(8 << 20))
    asker.become()
    job = Watch(asker, request)

    # Twice, so pkexec has something that ends and this has no terminal.
    os.fork() and os._exit(0)
    os.setsid()
    os.fork() and os._exit(0)
    null = os.open('/dev/null', os.O_RDWR)
    for fd in (0, 1, 2):
        os.dup2(null, fd)
    os.chdir('/')

    def asked(*_):
        job.asked = True
    signal.signal(signal.SIGTERM, asked)
    signal.signal(signal.SIGHUP, signal.SIG_IGN)
    try:
        turn = take_turn(asker)                             # noqa: F841 - held
        # What the one before wrote on its way out is not about this one.
        job.forget('done', 'failed', 'ready', 'stopped-how')
        work = f'{RUN}/{asker.uid}'
        with Root(asker):
            end_leftovers()
            os.makedirs(work, mode=0o700, exist_ok=True)
            os.chown(work, asker.uid, asker.gid)
        config_path = work + '/config.json'
        fd = os.open(config_path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC
                     | os.O_NOFOLLOW, 0o600)
        with os.fdopen(fd, 'w', encoding='utf-8') as f:
            json.dump(job.config, f)
        try:
            job.run(config_path, work)
        finally:
            os.remove(config_path)
    except Exception as e:
        job.say('failed', f'{type(e).__name__}: {e}')
        if job.box:
            job.stop_box()
    finally:
        job.finish()


def ufw(action, port):
    port = int(port)
    if not 1 <= port <= 65535:
        raise SystemExit('not a port')
    if not os.path.exists('/usr/sbin/ufw'):
        return
    for net in LAN4[:3]:
        rule = f'allow proto tcp from {net} to any port {port}'.split()
        code, said = run(['ufw', *(['delete'] if action == 'remove' else []),
                          *rule])
        if code and action == 'add':
            raise SystemExit(said[:200] or 'ufw would not change')


def main(argv):
    if os.geteuid() != 0:
        raise SystemExit('sabi-vpn-root is started by SABI-VPN, through pkexec')
    os.umask(0o022)
    asker = Asker()
    os.makedirs(RUN, mode=0o755, exist_ok=True)
    if argv == ['up']:
        up(asker)
    elif argv == ['release'] or argv == ['reset']:
        said = release()
        if argv == ['reset']:
            end_leftovers()
        if said:
            raise SystemExit(said)
    elif len(argv) == 2 and argv[0] in ('ufw-add', 'ufw-remove'):
        ufw(argv[0][4:], argv[1])
    else:
        raise SystemExit('sabi-vpn-root: no such command')


if __name__ == '__main__':
    main(sys.argv[1:])
