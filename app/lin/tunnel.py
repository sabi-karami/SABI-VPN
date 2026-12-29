"""tun.py for Linux: the adapter brought up by sabi-vpn-root instead of an
elevated PowerShell.

The window's half of it stays tun.Tun's - the same folder, the same files,
the same questions - and only what starts, stops and lifts is different. The
sing-box configuration is tun.build_config's with four things changed for
Linux (linuxify).
"""

import hashlib
import ipaddress
import json
import os
import re
import subprocess
import time

import paths
import sweep
import tun

HELPER = '/usr/lib/sabi-vpn/sabi-vpn-root'
HELD = '/run/sabi-vpn/held'
# Kept in step with root_helper.py, which clears both away afterwards.
TABLE = 2122
FIRST_RULE = 9100

LAN = ('10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16')
NEVER = ('169.254.0.0/16', '224.0.0.0/4', '255.255.255.255/32')

REFUSED = 'The password was not given, so nothing was changed.'


def name_rx(names):
    """Programs by file name, whatever the case and wherever they are. Linux
    adds " (deleted)" to one that was updated while running."""
    return ('(?i)/(' + '|'.join(re.escape(str(n)) for n in names)
            + r')( \(deleted\))?$')


def linuxify(config):
    """A sing-box configuration made for Windows, for Linux.

    - A routing table and rule numbers of our own, so that they can be told
      from anybody else's when they have to be cleared away.
    - The private ranges are not kept out here, or a lookup sent to the
      router would go to the router, and so to the line. sabi-vpn-root's own
      rules send the local network round the adapter, all but those lookups
      (lan_rules); what comes in anyway is sent straight.
    - Programs are matched on their path, in any case: sing-box compares
      names exactly, and `Telegram` is not `telegram`.
    """
    out = json.loads(json.dumps(config))
    for inbound in out.get('inbounds') or ():
        if inbound.get('type') != 'tun':
            continue
        inbound['iproute2_table_index'] = TABLE
        inbound['iproute2_rule_index'] = FIRST_RULE
        kept = [n for n in inbound.get('route_exclude_address') or ()
                if n not in LAN and n not in NEVER]
        inbound['route_exclude_address'] = list(NEVER) + kept
    rules = (out.get('route') or {}).get('rules') or []
    for part in (rules, (out.get('dns') or {}).get('rules') or []):
        for rule in part:
            if rule.get('process_name'):
                rule['process_path_regex'] = [name_rx(rule.pop('process_name'))]
    at = next((i + 1 for i, r in enumerate(rules)
               if r.get('action') == 'hijack-dns'), None)
    if at is not None:
        rules.insert(at, {'ip_cidr': list(LAN), 'action': 'route',
                          'outbound': 'direct'})
    return out


_build = tun.build_config


def build_config(port, keep=(), own=(), carriers=(), *args, **kw):
    return linuxify(_build(port, keep, [os.path.realpath(p) for p in own if p],
                           [os.path.realpath(p) for p in carriers if p],
                           *args, **kw))


def line_dns(files=('/run/systemd/resolve/resolv.conf', '/etc/resolv.conf')):
    """The first resolver this line was given, past systemd's own stub and
    the adapter's."""
    ours = ipaddress.ip_network('198.18.0.0/15')
    for path in files:
        try:
            with open(path, encoding='utf-8', errors='replace') as f:
                lines = f.read().splitlines()
        except OSError:
            continue
        for line in lines:
            parts = line.split()
            if len(parts) < 2 or parts[0] != 'nameserver':
                continue
            try:
                addr = ipaddress.IPv4Address(parts[1])
            except ValueError:
                continue
            if not (addr.is_loopback or addr.is_unspecified or addr in ours):
                return str(addr)
    return None


def exits():
    """Every exit address this copy knows. The kill switch's block lets TCP
    out to these alone, so a reconnect can get through it."""
    found = []
    for name in paths.SERVER_DIRS:
        folder = os.path.join(paths.DATA_DIR, name)
        for file in sweep.configs_in(folder):
            addr = sweep.config_address(folder, file)
            if addr and addr not in found:
                found.append(addr)
    return found[:4000]


def ask_root(*args, text=None, timeout=300):
    """sabi-vpn-root through the password prompt: (ok, what it said). Refused -
    the prompt closed, or nobody there to ask - is REFUSED."""
    try:
        done = subprocess.run(['pkexec', HELPER, *map(str, args)], input=text,
                              capture_output=True, text=True, timeout=timeout)
    except (OSError, subprocess.SubprocessError) as e:
        return False, f'could not ask for the password: {e}'
    if done.returncode in (126, 127):
        return False, REFUSED
    said = done.stderr.strip().splitlines()
    return done.returncode == 0, said[-1][:300] if said else ''


def explain(error):
    kind, _, detail = str(error).partition(':')
    if kind == 'tun-missing':
        return ('sing-box is not beside SABI-VPN, so there is no adapter to '
                'bring up. Install the SABI-VPN package again.')
    if kind == 'tun-refused':
        return ('The password was not given, so the adapter was not brought '
                'up.')
    if kind == 'tun-failed':
        detail = detail.strip()
        return ('The network adapter did not come up'
                + (f': {detail[:200]}' if detail else '.'))
    return None


class Tun(tun.Tun):
    def start(self, port, keep=(), watch=None, own=(), carriers=(),
              split_rules=None, hold=False, config=None):
        if not available():
            raise RuntimeError('tun-missing: sing-box was not found')
        self.stop()
        os.makedirs(self.dir, exist_ok=True)
        self._remove('ready', 'failed', 'stop', 'done', 'sing-box.pid',
                     'sing-box.out', 'sing-box.err', 'sing-box.log',
                     'held', 'watch', 'stopped-how')
        self.set_hold(hold)
        log = self._path('sing-box.log')
        if config is not None:
            built = linuxify(config)
            built['log'] = dict(built.get('log') or {}, output=log)
            mark = 'configs:' + hashlib.sha256(json.dumps(
                built, sort_keys=True).encode('utf-8')).hexdigest()
        else:
            built = tun.build_config(
                port, keep, own, carriers, log, split_rules=split_rules,
                line_resolver=tun.line_dns_checked() if split_rules else None)
            mark = self.fingerprint(port, own=own, carriers=carriers,
                                    split_rules=split_rules)
        with open(self._path('state.json'), 'w', encoding='utf-8') as f:
            json.dump({'port': port, 'watch': watch, 'since': time.time(),
                       'fingerprint': mark}, f)
        ok, said = ask_root('up', text=json.dumps({
            'dir': self.dir, 'config': built, 'watch': int(watch or 0),
            'ui': os.getpid(),
            'exits': [str(k) for k in keep or ()] + exits()}))
        if not ok:
            self._remove('state.json', 'hold')
            raise RuntimeError(('tun-refused: ' if said == REFUSED
                                else 'tun-failed: ') + said)
        deadline = time.time() + tun.STARTUP_SECONDS + 20
        while time.time() < deadline:
            if os.path.exists(self._path('ready')):
                return self.record()
            if os.path.exists(self._path('done')):
                break
            time.sleep(0.2)
        said = self._why()
        self.stop()
        raise RuntimeError(f'tun-failed: {said or "it did not come up in time"}')

    def stop(self, wait=tun.STOP_SECONDS):
        """And until sabi-vpn-root is finished: sing-box is gone a moment before
        the routes and rules it left are."""
        was_up = super().stop(wait)
        end = time.time() + 6
        while (was_up and not os.path.exists(self._path('done'))
               and time.time() < end):
            time.sleep(0.1)
        return was_up

    def _kill(self, pid):
        """sing-box runs as this user, so ending it needs no prompt."""
        import signal
        for sig in (signal.SIGTERM, signal.SIGKILL):
            try:
                os.kill(pid, sig)
            except OSError:
                return
            end = time.time() + 3
            while self.alive(pid) and time.time() < end:
                time.sleep(0.1)

    def _lift(self, stem):
        ok, said = ask_root('release')
        self.release_said = '' if ok or said == REFUSED else said
        return self.release_said

    def reset_network(self):
        ok, said = ask_root('reset')
        if said == REFUSED:
            return False, 'cancelled'
        self._remove('state.json', 'stop', 'ready', 'sing-box.pid', 'hold',
                     'held', 'watch', 'done')
        if not ok or firewall_held():
            return False, said or 'Something of the block is still there.'
        return True, 'Nothing of SABI-VPN is holding traffic.'

    def set_lock(self, on, programs=None):
        return (not on), ('' if not on else 'The lock is not in the Linux '
                          'version.')


def available():
    return bool(paths.singbox_exe()) and os.path.isfile(HELPER)


def firewall_held(values_of=None):
    return os.path.exists(HELD)


def install():
    tun.build_config = build_config
    tun.line_dns = line_dns
    tun.available = available
    tun.is_admin = lambda: os.geteuid() == 0
    tun.firewall_held = firewall_held
    tun.lock_on = lambda values_of=None: False
    tun.lock_state = lambda *_, **__: {
        'on': False, 'problems': [], 'leaks': '', 'leakCount': 0, 'deep': False}
    tun.explain = explain
    tun.Tun = Tun
