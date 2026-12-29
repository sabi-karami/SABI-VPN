"""The rest of the machine, asked the Linux way: programs and the ports they
hold, the sealed passwords, the browsers, the time zone, the firewall for
Share on Wi-Fi. Each function here stands in for the one of the same name in
the module install() puts it in.
"""

import functools
import json
import os
import re
import secrets
import subprocess

import paths

SERVICE = 'org.sabi.Vpn'


def clean_env():
    """This process's environment without what it set for its own window."""
    from lin import OURS
    return {k: v for k, v in os.environ.items() if k not in OURS}


def open_path(target):
    """A folder, a file or a page, in whatever the desktop opens it with."""
    subprocess.Popen(['xdg-open', str(target)], env=clean_env(),
                     stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                     stderr=subprocess.DEVNULL, start_new_session=True)


def show_file(path):
    """The folder a file is in, with the file itself picked out - or only the
    folder, where the file manager cannot be asked for that."""
    try:
        from gi.repository import Gio, GLib
        name = 'org.freedesktop.FileManager1'
        Gio.bus_get_sync(Gio.BusType.SESSION, None).call_sync(
            name, '/org/freedesktop/FileManager1', name, 'ShowItems',
            GLib.Variant('(ass)', ([GLib.filename_to_uri(path, None)], '')),
            None, Gio.DBusCallFlags.NONE, 8000, None)
    except Exception:
        open_path(os.path.dirname(path))


def open_link(url, *_, **__):
    """webbrowser.open, without this window's own display settings."""
    if not str(url).startswith(('https://', 'http://')):
        return False
    open_path(url)
    return True


# -- programs ----------------------------------------------------------------

def program_of(pid):
    """The full path of the program a process runs, or None."""
    try:
        return os.readlink(f'/proc/{pid}/exe').removesuffix(' (deleted)')
    except OSError:
        return None


def programs():
    """{pid: path} for this user's own processes."""
    out = {}
    for name in os.listdir('/proc'):
        if name.isdigit():
            path = program_of(name)
            if path:
                out[int(name)] = path
    return out


def program_on(port):
    """engine.program_on: the program listening on this local port."""
    import engine
    try:
        pid = engine.px._read_tcp_table().get(int(port))
    except Exception:
        return None
    return program_of(pid) if pid else None


# Under /usr/lib and the like, and never what somebody means to route.
NOT_OFFERED = re.compile(
    r'^(bash|sh|dash|zsh|fish|systemd|dbus-.*|gnome-(?!chess|sudoku).*|gvfs.*|'
    r'gsd-.*|ibus.*|pipewire.*|wireplumber|pulseaudio|xwayland|xdg-.*|'
    r'at-spi.*|goa-.*|evolution-.*|tracker-.*|localsearch.*|mutter.*|gjs.*|'
    r'relay-.*|sing-box|webkit.*|bwrap|snap.*|sleep|cat|ssh-agent|'
    r'gcr-.*|dconf-.*|xdg|gdm-.*|nautilus|update-notifier|speech-.*)$', re.I)


def running_apps():
    names = {os.path.basename(p).lower() for p in programs().values()}
    return sorted(n for n in names if not NOT_OFFERED.match(n))


def normalize_app(text):
    """split.normalize_app: the program's file name, lowercased. There is no
    ending to add on Linux. An application's own entry (.desktop) is read for
    the program it starts."""
    import split
    text = str(text or '').strip().strip('"')
    if text.endswith('.desktop'):
        text = program_in(text) or ''
    name = os.path.basename(text).lower()
    if not name or any(c in name for c in '<>:"|?*\0'):
        raise split.Invalid(f'{text!r} is not a program')
    return name


def program_in(desktop_file):
    """What a .desktop file starts, following a link to the real program:
    google-chrome is a link to a script beside the program, chrome."""
    import shlex
    try:
        with open(desktop_file, encoding='utf-8', errors='replace') as f:
            found = re.search(r'^Exec=(.+)$', f.read(), re.M)
        words = shlex.split(found.group(1)) if found else []
    except (OSError, ValueError):
        return None
    if words and os.path.basename(words[0]) == 'env':
        words = [w for w in words[1:] if '=' not in w]
    if not words:
        return None
    if os.path.basename(words[0]) == 'snap' and len(words) > 2:
        return next((w for w in words[2:] if not w.startswith('-')), None)
    if '/snap/bin/' in words[0]:
        # A link to snap itself, which starts the program of that name.
        name = os.path.basename(words[0]).rpartition('.')[2]
        return 'chrome' if name == 'chromium' else name
    import shutil
    path = os.path.realpath(shutil.which(words[0]) or words[0])
    return KNOWN.get(os.path.basename(path), path)


# Started by a script of another name than the program it ends up running.
KNOWN = {'google-chrome': 'chrome', 'google-chrome-stable': 'chrome',
         'microsoft-edge': 'msedge', 'microsoft-edge-stable': 'msedge',
         'brave-browser': 'brave', 'brave-browser-stable': 'brave',
         'chromium-browser': 'chrome', 'vivaldi': 'vivaldi-bin',
         'vivaldi-stable': 'vivaldi-bin'}


# -- sealed passwords --------------------------------------------------------
#
# What DPAPI is on Windows: a key that belongs to the signed-in user and is
# not in SABI-VPN's folder. It is kept in the desktop's keyring (Secret Service).
# With no keyring to ask, it is a file only this user can read - weaker, and
# marked as such in the blob, so the two are never mixed up.

MARK_RING, MARK_FILE = b'RLk1', b'RLf1'


def _ring_key(make):
    import gi
    gi.require_version('Secret', '1')
    from gi.repository import Secret
    schema = Secret.Schema.new(SERVICE, Secret.SchemaFlags.NONE,
                               {'use': Secret.SchemaAttributeType.STRING})
    which = {'use': 'demo' if paths.DEMO else 'seal'}
    got = Secret.password_lookup_sync(schema, which, None)
    if not got and make:
        got = secrets.token_hex(32)
        if not Secret.password_store_sync(schema, which,
                                          Secret.COLLECTION_DEFAULT,
                                          'SABI-VPN', got, None):
            return None
    return bytes.fromhex(got) if got else None


def _file_key(make):
    path = os.path.join(paths.STATE_DIR, 'seal.key')
    try:
        with open(path, 'rb') as f:
            got = f.read()
        if len(got) == 32:
            return got
    except OSError:
        pass
    if not make:
        return None
    os.makedirs(paths.STATE_DIR, exist_ok=True)
    got = secrets.token_bytes(32)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, 'wb') as f:
        f.write(got)
    return got


@functools.lru_cache(maxsize=4)
def _key(mark, make):
    try:
        return (_ring_key if mark == MARK_RING else _file_key)(make)
    except Exception:
        return None


def seal(raw, unprotect=False):
    """windscribe._dpapi: sealed bytes, opened bytes, or None."""
    try:
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM
        if unprotect:
            mark = raw[:4]
            key = (_key(mark, False) or _key(mark, True)
                   if mark in (MARK_RING, MARK_FILE) else None)
            return AESGCM(key).decrypt(raw[4:16], raw[16:], mark) if key else None
        for mark in (MARK_RING, MARK_FILE):
            key = _key(mark, True)
            if key:
                nonce = secrets.token_bytes(12)
                return mark + nonce + AESGCM(key).encrypt(nonce, raw, mark)
    except Exception:
        pass
    return None


def only_mine(path):
    """windscribe._lock_down: readable by this user and nobody else."""
    try:
        os.chmod(path, 0o600)
        return True
    except OSError:
        return False


# -- Share on Wi-Fi ----------------------------------------------------------

def _ufw_on():
    try:
        with open('/etc/ufw/ufw.conf', encoding='utf-8') as f:
            return bool(re.search(r'^\s*ENABLED\s*=\s*yes', f.read(), re.M | re.I))
    except OSError:
        return False


def _ufw_note(port):
    return os.path.join(paths.STATE_DIR, f'ufw-{int(port)}')


def probe_network(port, fresh=False):
    """engine.probe_network: whether other devices are let in, and this
    machine's addresses. ufw's rules are root's to read, so what is known of
    them is what SABI-VPN itself added."""
    adapters = []
    try:
        said = subprocess.run(['ip', '-j', '-4', 'address', 'show', 'up'],
                              capture_output=True, text=True, timeout=5).stdout
        for nic in json.loads(said or '[]'):
            for a in nic.get('addr_info') or ():
                name = nic.get('ifname', '')
                if not re.match(r'(lo|docker|br-|veth|virbr|lxc|tun|tap|wg)', name):
                    alias = 'Wi-Fi' if name.startswith('wl') else name
                    adapters.append({'ip': a.get('local'), 'alias': alias,
                                     'category': 'Private'})
    except (OSError, subprocess.SubprocessError, ValueError):
        return None
    found = os.path.exists(_ufw_note(port))
    return {'rule': not _ufw_on() or found, 'found': found,
            'adapters': adapters}


def change_firewall(action, port, timeout=180, drop=None):
    """engine.change_firewall: the ufw rule, behind the password prompt.
    With ufw off - Ubuntu's default - nothing is blocking and nothing is
    asked. `drop` is the port sharing is moving off; its rule goes once the
    new one is in, and one that will not go is no reason to say no."""
    from lin.tunnel import ask_root
    note = _ufw_note(port)
    if action == 'add' and drop:
        ok, said = change_firewall('add', port, timeout)
        if ok:
            change_firewall('remove', drop, timeout)
        return ok, said
    if action == 'add' and not _ufw_on():
        return True, ''
    if action == 'remove' and not os.path.exists(note):
        return True, ''
    ok, said = ask_root(f'ufw-{action}', int(port), timeout=timeout)
    if ok and action == 'add':
        with open(note, 'w', encoding='ascii') as f:
            f.write('added by SABI-VPN\n')
    elif ok:
        os.remove(note)
    return ok, said


# -- the browsers and the time zone (guard.py) -------------------------------

HOME = os.path.expanduser('~')
CONFIG = os.environ.get('XDG_CONFIG_HOME') or os.path.join(HOME, '.config')
FLAT = os.path.join(HOME, '.var', 'app')
SNAP = os.path.join(HOME, 'snap')

# Program name: what people call it, and where its profiles are - the plain
# package, then snap and Flatpak.
CHROMIUMS = {
    'chrome': ('Chrome', (f'{CONFIG}/google-chrome',
                          f'{FLAT}/com.google.Chrome/config/google-chrome')),
    'chromium': ('Chromium', (f'{CONFIG}/chromium',
                              f'{SNAP}/chromium/common/chromium',
                              f'{FLAT}/org.chromium.Chromium/config/chromium')),
    'msedge': ('Edge', (f'{CONFIG}/microsoft-edge',
                        f'{FLAT}/com.microsoft.Edge/config/microsoft-edge')),
    'brave': ('Brave', (f'{CONFIG}/BraveSoftware/Brave-Browser',
                        f'{FLAT}/com.brave.Browser/config/BraveSoftware/Brave-Browser')),
    'vivaldi-bin': ('Vivaldi', (f'{CONFIG}/vivaldi',)),
    'thorium': ('Thorium', (f'{CONFIG}/thorium',)),
    'opera': ('Opera', (f'{CONFIG}/opera',)),
}
FIREFOXES = {'firefox': 'Firefox', 'firefox-bin': 'Firefox',
             'librewolf': 'LibreWolf', 'waterfox': 'Waterfox'}
FIREFOX_HOMES = (f'{HOME}/.mozilla/firefox', f'{CONFIG}/mozilla/firefox',
                 f'{SNAP}/firefox/common/.mozilla/firefox',
                 f'{FLAT}/org.mozilla.firefox/.mozilla/firefox')


def chromium_profiles(exe, env=None):
    found = []
    for base in CHROMIUMS[exe][1]:
        if not os.path.isdir(base):
            continue
        for name in ['', *sorted(os.listdir(base))]:
            if name in ('', 'Default') or name.startswith('Profile '):
                path = os.path.join(base, name, 'Preferences')
                if os.path.isfile(path):
                    found.append(path)
    return found


def open_browsers(listing=None):
    names = {**{k: v[0] for k, v in CHROMIUMS.items()}, **FIREFOXES}
    here = programs().values() if listing is None else listing
    seen = []
    for path in here:
        base = os.path.basename(path).lower()
        # Ubuntu's Chromium is a snap whose program is called chrome.
        name = ('Chromium' if base == 'chrome' and 'chromium' in path.lower()
                else names.get(base))
        if name and name not in seen:
            seen.append(name)
    return seen


def current_zone():
    try:
        return os.readlink('/etc/localtime').split('/zoneinfo/', 1)[1]
    except (OSError, IndexError):
        return ''


def set_zone(zone):
    """The system's zone. It is the administrator's to change on Ubuntu, so
    this can ask for a password; not asked when there is nothing to change,
    and a refusal is left at that rather than asked again every few seconds."""
    if not zone or zone == current_zone():
        return
    try:
        subprocess.run(['timedatectl', 'set-timezone', zone],
                       capture_output=True, timeout=120)
    except (OSError, subprocess.SubprocessError):
        pass


def known_zone(zone):
    path = os.path.join('/usr/share/zoneinfo', str(zone or ''))
    return zone if zone and '..' not in zone and os.path.isfile(path) else None


LOCATION = ('org.gnome.system.location', 'enabled')


def location_value():
    try:
        said = subprocess.run(['gsettings', 'get', *LOCATION],
                              capture_output=True, text=True, timeout=10)
    except (OSError, subprocess.SubprocessError):
        return None
    return {'true': 'Allow', 'false': 'Deny'}.get(said.stdout.strip())


def set_location(value):
    if value not in ('Allow', 'Deny'):
        return
    try:
        subprocess.run(['gsettings', 'set', *LOCATION,
                        'true' if value == 'Allow' else 'false'],
                       capture_output=True, timeout=10)
    except (OSError, subprocess.SubprocessError) as e:
        raise OSError(str(e))


# -- About: a newer release, and a report ------------------------------------

PACKAGE = re.compile(r'sabi-vpn_[\w.+~-]+_amd64\.deb')


def has_package(release):
    return any(PACKAGE.fullmatch(str(a.get('name') or ''))
               for a in release.get('assets') or () if isinstance(a, dict))


def with_package(releases):
    """The releases that have this package in them. One made for Windows
    alone is nothing to offer here."""
    return [r for r in releases if isinstance(r, dict) and has_package(r)] \
        if isinstance(releases, list) else []


def system():
    """report.system: 'Linux', and which one, on which desktop."""
    import platform
    try:
        name = platform.freedesktop_os_release().get('PRETTY_NAME') or 'Linux'
    except OSError:
        name = 'Linux'
    here = [os.environ.get(k, '') for k in ('XDG_CURRENT_DESKTOP',
                                            'XDG_SESSION_TYPE')]
    return 'Linux', ', '.join(
        [name, *(v for v in here if re.fullmatch(r'[\w:.-]{1,40}', v))])


# -- the pinner --------------------------------------------------------------

def pin_argv(self, folder, out, route, port, max_ips, test):
    """Pin._argv for resolve-ovpn-remote.sh, which prints the same lines."""
    import pin
    import sweep
    argv = ['env', f'OVPN_STATE_DIR={paths.STATE_DIR}', 'bash',
            sweep.library_path(), '--path', folder, '--out-dir', out,
            '--max-ips', str(max_ips), '--no-auth']
    where = (pin.system_proxy() if route == 'system'
             else ('127.0.0.1', port) if route == 'proxy' else None)
    argv += (['--proxy', f'http://{where[0]}:{where[1]}'] if where
             else ['--doh-via', 'direct'])
    return argv + ([] if test else ['--no-test'])


def install():
    os.startfile = open_path
    import webbrowser
    webbrowser.open = open_link

    import windscribe
    windscribe._dpapi = seal
    windscribe._lock_down = only_mine
    windscribe._grant_current_user = lambda path: True

    import split
    split.normalize_app = normalize_app

    import guard
    guard.CHROMIUM_DATA = CHROMIUMS
    guard.NAMES = {**{k: v[0] for k, v in CHROMIUMS.items()}, **FIREFOXES}
    guard.BROWSERS = tuple(guard.NAMES)
    guard.chromium_profiles = chromium_profiles
    guard.open_browsers = open_browsers
    guard.windows_zone = known_zone
    guard.current_zone, guard.set_zone = current_zone, set_zone
    guard.location_value, guard.set_location = location_value, set_location
    describe = guard.Geo.describe

    def describe_here(self):
        place = describe(self)
        if place and place['zone'] != current_zone():
            # The password was not given: say so, rather than the zone that
            # was asked for.
            place['zone'] = 'time zone not changed'
        return place
    guard.Geo.describe = describe_here
    one_home = guard.set_firefox

    def set_firefox(tag, prefs, on):
        n = 0
        for home in FIREFOX_HOMES:
            guard.FIREFOX_PROFILES = home
            n += one_home(tag, prefs, on)
        return n
    guard.set_firefox = set_firefox

    import sweep
    sweep.LIBRARY = 'resolve-ovpn-remote.sh'
    from lin import gproxy
    import pin
    pin.RUNS_HERE = True
    pin.system_proxy = gproxy.current
    pin.Pin._argv = pin_argv

    import updates
    updates.carries = has_package
    newest = updates.newest
    updates.newest = lambda releases: newest(with_package(releases))
    import report
    report.system = system

    import linepage
    import nordwindow
    import protonwindow
    import surfsharkwindow
    from lin import captcha, gtkwin
    nordwindow.proxy_argument = gtkwin.sign_in_through
    surfsharkwindow.screen_height = gtkwin.screen_height
    linepage.windows_proxy = gproxy.is_set
    import uishot
    uishot.shot = gtkwin.shot
    protonwindow.Window, protonwindow.target = captcha.Window, captcha.target

    import engine
    engine.program_on = program_on
    engine.probe_network = probe_network
    engine.change_firewall = change_firewall
