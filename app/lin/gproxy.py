"""winproxy.py for GNOME: the desktop's proxy setting, and putting it back.

The same rule as there: what the setting said before goes to a file before
anything is changed, every key of it, and comes back exactly.

The setting is org.gnome.system.proxy, which Ubuntu's browsers and most of
its programs follow. A desktop that keeps its proxy somewhere else (KDE) is
refused in words rather than set to something nothing reads.
"""

import ast
import json
import os
import shutil
import subprocess

ROOT = 'org.gnome.system.proxy'
KINDS = ('http', 'https', 'ftp', 'socks')
KEYS = ((ROOT, 'autoconfig-url'), (ROOT, 'ignore-hosts'),
        *((f'{ROOT}.{kind}', key) for kind in KINDS
          for key in ('host', 'port')),
        (f'{ROOT}.http', 'use-authentication'),
        # Last: it is what puts the rest in force.
        (ROOT, 'mode'))

# This machine, and the network it sits on.
BYPASS = ('localhost', '127.0.0.0/8', '::1', '10.0.0.0/8', '172.16.0.0/12',
          '192.168.0.0/16', '169.254.0.0/16', '*.local')

NOT_HERE = ('This desktop does not use the GNOME proxy setting, so Proxy mode '
            'has nothing to set. Use Tunnel instead (Settings, Routing).')


def _gsettings(*args):
    try:
        return subprocess.run(['gsettings', *args], capture_output=True,
                              text=True, timeout=10, stdin=subprocess.DEVNULL)
    except (OSError, subprocess.SubprocessError) as e:
        raise OSError(f'could not reach the desktop settings: {e}')


def supported(env=None):
    env = os.environ if env is None else env
    desktop = env.get('XDG_CURRENT_DESKTOP', '').upper()
    return bool(shutil.which('gsettings')) and 'KDE' not in desktop


def chrome_follows(env=None):
    """Whether Chrome and its relatives take their proxy from this setting.
    Chromium asks which desktop it is on first (base/nix/xdg_util.cc, and the
    switch in net's proxy_config_service_linux.cc), and on Xfce, LXQt and any
    it does not know, it looks at nothing but its own environment."""
    env = os.environ if env is None else env
    names = {n.strip() for n in env.get('XDG_CURRENT_DESKTOP', '').split(':')}
    if names & {'Unity', 'Deepin', 'GNOME', 'X-Cinnamon', 'Pantheon', 'UKUI',
                'COSMIC'}:
        return True
    if names & {'XFCE', 'LXQt', 'KDE'}:
        return False
    return (env.get('DESKTOP_SESSION') in ('deepin', 'gnome', 'mate', 'ukui')
            or 'GNOME_DESKTOP_SESSION_ID' in env)


def parse(listing):
    """`gsettings list-recursively` as {(schema, key): text}, the text being
    exactly what `gsettings set` takes back."""
    out = {}
    for line in listing.splitlines():
        parts = line.split(' ', 2)
        if len(parts) == 3:
            out[(parts[0], parts[1])] = parts[2].strip()
    return out


def read_current():
    done = _gsettings('list-recursively', ROOT)
    found = parse(done.stdout)
    if (ROOT, 'mode') not in found:
        raise OSError(NOT_HERE)
    return {key: found[key] for key in KEYS if key in found}


def apply(values):
    for key in KEYS:
        if key in values:
            done = _gsettings('set', *key, values[key])
            if done.returncode:
                raise OSError('could not change the proxy setting: '
                              + done.stderr.strip()[:200])


def _text(value):
    """A GVariant string value, without its quotes."""
    try:
        return str(ast.literal_eval(value or "''"))
    except (ValueError, SyntaxError):
        return ''


def _hosts(value):
    """An `as` value as a list; an empty one is written `@as []`."""
    try:
        got = ast.literal_eval((value or '').removeprefix('@as').strip())
        return [str(h) for h in got] if isinstance(got, list) else []
    except (ValueError, SyntaxError):
        return []


def manual(now):
    """(host, port) those settings send web traffic to, or None."""
    if _text(now.get((ROOT, 'mode'))) != 'manual':
        return None
    for kind in ('https', 'http'):
        host = _text(now.get((f'{ROOT}.{kind}', 'host')))
        port = now.get((f'{ROOT}.{kind}', 'port'), '0')
        if host and port.isdigit() and int(port):
            return host, int(port)
    return None


def current():
    """The proxy the desktop is on, or None: what pin.system_proxy() answers
    on Windows."""
    try:
        return manual(read_current())
    except OSError:
        return None


def is_set():
    """Whether the desktop goes out by a proxy at all, its address given or
    worked out: linepage.windows_proxy."""
    try:
        return _text(read_current()[(ROOT, 'mode')]) in ('manual', 'auto')
    except OSError:
        return False


class SystemProxy:
    """Sets the desktop's proxy, and holds on to what was there before."""

    def __init__(self, save_path):
        self.save_path = save_path

    def stashed(self):
        try:
            with open(self.save_path, encoding='utf-8') as f:
                return json.load(f)
        except (OSError, ValueError):
            return None

    def _stash(self, values):
        os.makedirs(os.path.dirname(self.save_path), exist_ok=True)
        tmp = f'{self.save_path}.tmp'
        was = manual(values)
        with open(tmp, 'w', encoding='utf-8') as f:
            json.dump({'gnome': [[*key, value]
                                 for key, value in values.items()],
                       # The proxy it was on, as main.Api._via reads it.
                       'legacy': {'ProxyEnable': int(bool(was)), 'ProxyServer':
                                  f'{was[0]}:{was[1]}' if was else ''}},
                      f, indent=2)
        os.replace(tmp, self.save_path)

    def engage(self, host, port):
        """Point the desktop at our proxy. An existing stash is never
        overwritten: the first one is the true one."""
        if not supported():
            raise OSError(NOT_HERE)
        before = read_current()
        if not self.stashed():
            self._stash(before)
        want = {(ROOT, 'mode'): "'manual'"}
        for kind in KINDS:
            want[(f'{ROOT}.{kind}', 'host')] = f"'{host}'"
            want[(f'{ROOT}.{kind}', 'port')] = str(int(port))
        want[(f'{ROOT}.http', 'use-authentication')] = 'false'
        skip = _hosts(before.get((ROOT, 'ignore-hosts')))
        skip += [h for h in BYPASS if h not in skip]
        want[(ROOT, 'ignore-hosts')] = repr(skip)
        # Only what this desktop has: a key it lacks is not one to set.
        apply({k: v for k, v in want.items() if k in before})

    def restore(self):
        """Put back exactly what was there. Safe to call twice."""
        saved = self.stashed()
        if saved is None:
            return False
        rows = saved.get('gnome') if isinstance(saved, dict) else None
        apply({(r[0], r[1]): r[2] for r in rows or () if len(r) == 3})
        try:
            os.remove(self.save_path)
        except OSError:
            pass
        return True

    def engaged_for(self, port):
        now = current()
        return bool(now and now[0] == '127.0.0.1' and now[1] == int(port))
