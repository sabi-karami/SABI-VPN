"""The Linux package's own parts (app/lin), as far as any system can run them:
what they decide, not what Ubuntu does with it.

    python app/lin-test.py
"""

import json
import os
import signal
import subprocess
import sys
import tempfile
import threading
import types
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
for name in ('fcntl', 'pwd'):
    if os.name == 'nt':
        sys.modules[name] = types.ModuleType(name)

import split                                                 # noqa: E402
import tun                                                   # noqa: E402
import updates                                               # noqa: E402
from lin import (captcha, gproxy, gtkwin, host, root_helper, tunnel,  # noqa: E402
                 wording)

LISTING = """org.gnome.system.proxy autoconfig-url ''
org.gnome.system.proxy ignore-hosts ['localhost', '127.0.0.0/8', '::1']
org.gnome.system.proxy mode 'none'
org.gnome.system.proxy use-same-proxy true
org.gnome.system.proxy.ftp host ''
org.gnome.system.proxy.ftp port 0
org.gnome.system.proxy.http authentication-password ''
org.gnome.system.proxy.http host ''
org.gnome.system.proxy.http port 8080
org.gnome.system.proxy.http use-authentication false
org.gnome.system.proxy.https host ''
org.gnome.system.proxy.https port 0
org.gnome.system.proxy.socks host ''
org.gnome.system.proxy.socks port 0
"""


class Gsettings:
    """A desktop's proxy setting, kept in a dict."""

    def __init__(self, listing=LISTING):
        self.now = gproxy.parse(listing)
        self.order = []

    def __call__(self, *args):
        out = ''
        if args[0] == 'list-recursively':
            out = '\n'.join(f'{s} {k} {v}' for (s, k), v in self.now.items())
        else:
            self.now[(args[1], args[2])] = args[3]
            self.order.append(args[2])
        return types.SimpleNamespace(stdout=out, stderr='', returncode=0)


class Proxy(unittest.TestCase):
    def setUp(self):
        self.gs = Gsettings()
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        for p in (mock.patch.object(gproxy, '_gsettings', self.gs),
                  mock.patch.object(gproxy, 'supported', lambda: True)):
            p.start()
            self.addCleanup(p.stop)
        self.sp = gproxy.SystemProxy(os.path.join(self.dir.name, 's', 'before.json'))

    def test_there_and_back(self):
        before = dict(self.gs.now)
        self.sp.engage('127.0.0.1', 8877)
        self.assertEqual(gproxy.current(), ('127.0.0.1', 8877))
        self.assertTrue(self.sp.engaged_for(8877))
        self.assertEqual(self.gs.order[-1], 'mode')
        self.assertIn('192.168.0.0/16', self.gs.now[(gproxy.ROOT, 'ignore-hosts')])
        self.sp.engage('127.0.0.1', 9000)            # the first stash stands
        self.assertTrue(self.sp.restore())
        self.assertEqual(self.gs.now, before)
        self.assertFalse(self.sp.restore())

    def test_own_proxy_is_remembered(self):
        self.gs.now[(gproxy.ROOT, 'mode')] = "'manual'"
        self.gs.now[(gproxy.ROOT + '.https', 'host')] = "'127.0.0.1'"
        self.gs.now[(gproxy.ROOT + '.https', 'port')] = '10808'
        self.sp.engage('127.0.0.1', 8877)
        self.assertEqual(self.sp.stashed()['legacy'],
                         {'ProxyEnable': 1, 'ProxyServer': '127.0.0.1:10808'})

    def test_who_follows_it(self):
        for desktop, session, follows in (
                ('ubuntu:GNOME', '', True), ('X-Cinnamon', '', True),
                ('XFCE', 'xubuntu', False), ('LXQt', '', False),
                ('MATE', 'mate', True), ('', '', False)):
            env = {'XDG_CURRENT_DESKTOP': desktop, 'DESKTOP_SESSION': session}
            self.assertEqual(gproxy.chrome_follows(env), follows, desktop)

    def test_whether_one_is_set(self):
        self.assertFalse(gproxy.is_set())
        for mode in ('manual', 'auto'):
            self.gs.now[(gproxy.ROOT, 'mode')] = f"'{mode}'"
            self.assertTrue(gproxy.is_set())

    def test_empty_list(self):
        self.gs.now[(gproxy.ROOT, 'ignore-hosts')] = '@as []'
        self.sp.engage('127.0.0.1', 8877)
        self.assertIn('::1', self.gs.now[(gproxy.ROOT, 'ignore-hosts')])
        self.sp.restore()
        self.assertEqual(self.gs.now[(gproxy.ROOT, 'ignore-hosts')], '@as []')


class Config(unittest.TestCase):
    def test_linuxify(self):
        made = tun.build_config(8877, ['1.2.3.4'], ['/usr/lib/sabi-vpn/bin/sabi-vpn-python'],
                                ['/usr/bin/xray'],
                                split_rules={'mode': 'bypass', 'apps': ['telegram'],
                                             'guardUdp': ['firefox']})
        same = json.dumps(made)
        out = tunnel.linuxify(made)
        self.assertEqual(json.dumps(made), same)     # the one given is not touched
        inbound = out['inbounds'][0]
        self.assertEqual(inbound['iproute2_table_index'], root_helper.TABLE)
        self.assertIn(inbound['iproute2_rule_index'], root_helper.RULES)
        self.assertIn('1.2.3.4/32', inbound['route_exclude_address'])
        self.assertNotIn('192.168.0.0/16', inbound['route_exclude_address'])
        self.assertEqual(inbound['interface_name'], root_helper.NIC)
        rules = out['route']['rules']
        dns = next(i for i, r in enumerate(rules) if r['action'] == 'hijack-dns')
        self.assertEqual(rules[dns + 1]['outbound'], 'direct')
        self.assertIn('10.0.0.0/8', rules[dns + 1]['ip_cidr'])
        self.assertNotIn('process_name', json.dumps(out))

    def test_program_names(self):
        import re
        rx = re.compile(tunnel.name_rx(['telegram', 'gnome-maps']))
        self.assertTrue(rx.search('/opt/Telegram/Telegram'))
        self.assertTrue(rx.search('/usr/bin/gnome-maps (deleted)'))
        self.assertFalse(rx.search('/usr/bin/telegram-desktop'))
        self.assertFalse(rx.search('/home/telegram/other'))

    def test_line_dns(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, 'resolv.conf')
            with open(path, 'w', encoding='utf-8') as f:
                f.write('# x\nnameserver 127.0.0.53\nnameserver 198.18.0.2\n'
                        'nameserver fe80::1%2\nnameserver 192.168.1.1\n')
            self.assertEqual(tunnel.line_dns((d + '/none', path)), '192.168.1.1')


class Refusals(unittest.TestCase):
    def ask(self, code, err=''):
        done = types.SimpleNamespace(returncode=code, stderr=err, stdout='')
        with mock.patch.object(tunnel.subprocess, 'run', return_value=done):
            return tunnel.ask_root('release')

    def test_codes(self):
        self.assertEqual(self.ask(0), (True, ''))
        self.assertEqual(self.ask(126), (False, tunnel.REFUSED))
        self.assertEqual(self.ask(127), (False, tunnel.REFUSED))
        self.assertEqual(self.ask(1, 'a\nbroken\n'), (False, 'broken'))


class Hold(unittest.TestCase):
    def test_local_network_goes_round(self):
        rules = root_helper.lan_rules()
        for net in tunnel.LAN:
            mine = [r for r in rules if net in r]
            # Lookups into the adapter first, then everything else round it.
            self.assertEqual([r[-1] for r in mine],
                             [str(root_helper.TABLE)] * 2 + ['main'])
            self.assertEqual([r[r.index('ipproto') + 1] for r in mine[:2]],
                             ['udp', 'tcp'])
            at = [int(r[r.index('priority') + 1]) for r in mine]
            self.assertLess(max(at[:2]), at[2])
            for n in at:                 # cleared away, and before sing-box's
                self.assertIn(n, root_helper.RULES)
                self.assertLess(n, tunnel.FIRST_RULE)

    def test_rules(self):
        text = root_helper.hold_rules(['8.8.4.4', '8.8.4.4', '10.0.0.9', 'x; flush',
                                       '::1'])
        self.assertIn('ip daddr { 8.8.4.4 } meta l4proto tcp accept', text)
        self.assertNotIn('flush', text)
        self.assertNotIn('10.0.0.9', text)
        self.assertLess(text.index('dport 53 drop'), text.index('192.168.0.0/16'))
        self.assertIn('policy drop', text)
        self.assertNotIn('tcp accept', root_helper.hold_rules([]))


class Watching(unittest.TestCase):
    """The helper's loop, with sing-box, the clock and root's commands faked."""

    def job(self, d, script):
        os.makedirs(d, exist_ok=True)
        job = root_helper.Watch(types.SimpleNamespace(become=lambda: None), {
            'dir': d, 'config': {}, 'watch': 77, 'exits': ['8.8.4.4']})
        self.life, self.held, turn = {'box': True, 77: True}, [], [0]

        def lives():
            if not self.life['box'] and job.code is None:
                job.code = 1
            return self.life['box']

        def sleep(_):
            turn[0] += 1
            script(turn[0], job)
            self.assertLess(turn[0], 50, 'the loop did not end')

        def kill(*_):
            self.life['box'] = False
        job.box_lives = lives
        job.carries = lambda since: True
        job.point_dns = lambda: None
        real = os.path.exists
        fakes = dict(start_box=lambda *a: 4242, run=lambda *a, **k: (0, ''),
                     alive=lambda pid: self.life.get(pid),
                     hold=lambda e: self.held.append(e) or '', release=lambda: '',
                     Root=lambda a: mock.MagicMock())
        with mock.patch.multiple(root_helper, **fakes), \
                mock.patch.object(root_helper.time, 'sleep', sleep), \
                mock.patch.object(root_helper.os, 'kill', kill), \
                mock.patch.object(signal, 'SIGKILL', 9, create=True), \
                mock.patch.object(root_helper.os.path, 'exists', lambda p:
                                  str(p).startswith('/sys/') or real(p)):
            job.run('c', 'w')
        return job

    def run_with(self, script, *files):
        with tempfile.TemporaryDirectory() as d:
            for name in files:
                with open(os.path.join(d, name), 'w', encoding='utf-8'):
                    pass
            job = self.job(d, script)
            left = {}
            for name in os.listdir(d):
                with open(os.path.join(d, name), encoding='utf-8') as f:
                    left[name] = f.read()
            return job, left

    def test_asked_to_stop(self):
        def script(n, job):
            if n == 3:
                job.say('stop', '')
        _, left = self.run_with(script, 'hold')
        self.assertIn('ready', left)
        self.assertNotIn('failed', left)
        self.assertEqual(left['stopped-how'], 'asked')
        self.assertEqual(self.held, [])

    def test_crash_is_held(self):
        def script(n, job):
            self.life['box'] = n < 3
        _, left = self.run_with(script, 'hold')
        self.assertIn('stopped by itself', left['failed'])
        self.assertEqual(self.held, [['8.8.4.4']])

    def test_crash_without_the_kill_switch(self):
        def script(n, job):
            self.life['box'] = n < 3
        _, left = self.run_with(script)
        self.assertIn('failed', left)
        self.assertEqual(self.held, [])

    def test_worker_gone(self):
        def script(n, job):
            self.life[77] = n < 2
        _, left = self.run_with(script)
        self.assertIn('ended', left['failed'])

    def test_worker_gone_and_another_taken_up(self):
        def script(n, job):
            self.life[77] = n < 2
            if n == 4:
                self.assertTrue(job.there('held'))
                self.life[78] = True
                job.say('watch', '78')
            if n == 6:
                self.assertFalse(job.there('held'))
                job.say('stop', '')
        job, left = self.run_with(script, 'hold')
        self.assertEqual(job.watch, 78)
        self.assertNotIn('failed', left)


class Window(unittest.TestCase):
    def test_opening(self):
        size, least = gtkwin.fit((0, 27, 1920, 1053), 400 / 740, .85, (380, 640))
        self.assertEqual(size, (484, 895))
        self.assertEqual(least, (380, 640))
        self.assertEqual(gtkwin.fit((0, 0, 800, 600), 400 / 740, .85, (380, 640))[0][1], 600)

    def test_who_draws(self):
        for said, soft in (('swrast\n', True), ('kms_swrast\n', True),
                           ('iris\n', False), ('\n', False), ('', False)):
            done = types.SimpleNamespace(stdout=said)
            with mock.patch.object(gtkwin.subprocess, 'run', return_value=done):
                self.assertEqual(gtkwin.drawn_by_processor(), soft, said)
        with mock.patch.object(gtkwin.subprocess, 'run', side_effect=OSError):
            self.assertFalse(gtkwin.drawn_by_processor())
        compile(gtkwin.ASK_EGL, 'ASK_EGL', 'exec')
        self.assertEqual(gtkwin.page_facts(False, True), '')
        self.assertIn('relaySoft', gtkwin.page_facts(True, True))
        self.assertIn('relayChromeAside', gtkwin.page_facts(False, False))

    def test_leaving(self):
        """A thread that waits for ever does not keep the process, and what
        was to be done at exit is done."""
        code = ('import atexit, sys, threading\n'
                f'sys.path.insert(0, {HERE!r})\n'
                'from lin import gtkwin\n'
                'atexit.register(print, "put back")\n'
                'threading._register_atexit(gtkwin.leave)\n'
                'threading.Thread(target=threading.Event().wait).start()\n')
        done = subprocess.run([sys.executable, '-B', '-c', code], timeout=20,
                              capture_output=True, text=True)
        self.assertEqual((done.returncode, done.stdout.split()),
                         (0, ['put', 'back']), done.stderr)

    def test_place(self):
        saved = {'left': 960, 'top': 100, 'right': 1444, 'bottom': 995,
                 'screen': [1920, 1080]}
        self.assertEqual(gtkwin.restored(saved, (484, 895),
                                         lambda x, y: (0, 0, 1920, 1080)), (960, 100))
        x, y = gtkwin.restored(saved, (380, 640), lambda x, y: (0, 0, 1280, 720))
        self.assertEqual((x, y), (640, 67))
        self.assertIsNone(gtkwin.restored({'left': 1}, (1, 1), None))


    def test_widget_corner(self):
        screens = [(0, 27, 1920, 1053), (1920, 0, 1280, 720)]

        def work_at(x=None, y=None):
            return screens[1 if x is not None and x >= 1920 else 0]
        size = (224, 76)
        self.assertEqual(gtkwin.corner(None, size, work_at), (1680, 988))
        self.assertEqual(gtkwin.corner([40, 300], size, work_at), (40, 300))
        # Off the edge, under the top bar, or on a screen that has gone.
        self.assertEqual(gtkwin.corner([1800, 0], size, work_at), (1696, 27))
        self.assertEqual(gtkwin.corner([1850, 0], size, work_at), (1920, 0))
        self.assertEqual(gtkwin.corner([-90, 5], size, work_at), (0, 27))
        self.assertEqual(gtkwin.corner([2600, 900], size, lambda *_: screens[0]),
                         (1696, 900))
        self.assertIsNone(gtkwin.corner(None, size, lambda *_: None))

    def test_whole_script(self):
        """The bytes WebKit reads are the script, all of it."""
        for script in ('f("x")', 'f("Connecting…")', 'f("São Paulo · 🇧🇷")'):
            given = gtkwin.whole(script)
            self.assertEqual(given.encode()[:len(given)].decode(), script)

    def test_small_window_facts(self):
        self.assertIn('dataset.card', gtkwin.page_facts(False, True, card=True))
        self.assertNotIn('dataset.card', gtkwin.page_facts(True, True))


class Captcha(unittest.TestCase):
    def test_place(self):
        self.assertEqual(captcha.in_window((40.4, 100, 600, 801), 2),
                         (20, 50, 300, 400))
        self.assertEqual(captcha.in_window((-3, 0, 0, 0), 1), (0, 0, 1, 1))

    def test_one_answer(self):
        w = captcha.Window.__new__(captcha.Window)
        w._answer, w._done, w._view = {}, threading.Event(), None
        said = types.SimpleNamespace(is_string=lambda: True,
                                     to_string=lambda: 'tok')
        view = types.SimpleNamespace(evaluate_javascript_finish=lambda t: said)
        w._heard(view, None)
        w._end({'unavailable': 'late'})
        self.assertEqual(w.wait(), {'token': 'tok'})

    def test_no_window_to_go_in(self):
        with self.assertRaises(OSError):
            captcha.Window(captcha.target('https://x', None, [1, 2, 3, 4]))


class About(unittest.TestCase):
    def test_only_releases_with_a_package(self):
        def release(tag, *names):
            return {'tag_name': tag, 'html_url': 'https://github.com/sabi-karami/SABI-VPN/x',
                    'assets': [{'name': n} for n in names]}
        both = release('desktop-v0.5.0', 'SABI-VPN-windows-x64-0.5.0.zip',
                       'sabi-vpn_0.5.0-1_amd64.deb', 'sabi-vpn_0.5.0-1_amd64.deb.sha256')
        alone = release('desktop-v0.6.0', 'SABI-VPN-windows-x64-0.6.0.zip')
        found = updates.newest(host.with_package([alone, both, 'x']))
        self.assertEqual(found[1], 'desktop-v0.5.0')
        self.assertIsNone(updates.newest(host.with_package({'message': 'limit'})))
        # One release for every app, and one made for the phone alone.
        shared = release('v0.7.0', 'sabi-vpn-android-v0.7.0.apk', 'sabi-vpn_0.7.0-1_amd64.deb')
        phone = release('v0.8.0', 'sabi-vpn-android-v0.8.0.apk')
        with mock.patch.object(updates, 'carries', host.has_package):
            found = updates.newest(host.with_package([phone, shared, both]))
        self.assertEqual(found[1], 'v0.7.0')

    def test_system(self):
        with mock.patch('platform.freedesktop_os_release', create=True,
                        return_value={'PRETTY_NAME': 'Ubuntu 24.04.5 LTS'}), \
                mock.patch.dict(os.environ, {'XDG_CURRENT_DESKTOP': 'ubuntu:GNOME',
                                             'XDG_SESSION_TYPE': 'wayland'}):
            self.assertEqual(host.system(), (
                'Linux', 'Ubuntu 24.04.5 LTS, ubuntu:GNOME, wayland'))


class Programs(unittest.TestCase):
    def test_names(self):
        self.assertEqual(host.normalize_app('/opt/Telegram/Telegram'), 'telegram')
        with self.assertRaises(split.Invalid):
            host.normalize_app('  ')
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, 'a.desktop')
            for line, name in (('/usr/bin/google-chrome-stable %U', 'chrome'),
                               ('env A=1 /opt/x/Tool --go', 'tool'),
                               ('/usr/bin/snap run firefox %u', 'firefox'),
                               ('env B=x /snap/bin/firefox %u', 'firefox'),
                               ('/snap/bin/chromium %U', 'chrome'),
                               ('/snap/bin/telegram-desktop.telegram', 'telegram')):
                with open(path, 'w', encoding='utf-8') as f:
                    f.write(f'[Desktop Entry]\nExec={line}\n')
                self.assertEqual(host.normalize_app(path), name)

    def test_browsers(self):
        self.assertEqual(host.open_browsers(
            ['/snap/chromium/1/usr/lib/chromium-browser/chrome',
             '/opt/google/chrome/chrome', '/snap/firefox/2/usr/lib/firefox/firefox',
             '/usr/bin/bash']), ['Chromium', 'Chrome', 'Firefox'])

    def test_sealing(self):
        try:
            import cryptography                              # noqa: F401
        except ImportError:
            self.skipTest('cryptography is not installed here')
        with tempfile.TemporaryDirectory() as d, \
                mock.patch.object(host, '_ring_key', side_effect=OSError), \
                mock.patch.object(host.paths, 'STATE_DIR', d):
            host._key.cache_clear()
            sealed = host.seal(b'secret')
            self.assertTrue(sealed.startswith(host.MARK_FILE))
            self.assertNotIn(b'secret', sealed)
            self.assertEqual(host.seal(sealed, unprotect=True), b'secret')
            self.assertIsNone(host.seal(sealed[:-1] + b'x', unprotect=True))
            host._key.cache_clear()


class Sharing(unittest.TestCase):
    """The ufw rule sharing asks for, and the one it leaves behind."""

    def asked(self, there, *args, on=True, no=()):
        said = []

        def ask(what, port, timeout):
            said.append((what, port))
            return (what, port) not in no, ''
        with tempfile.TemporaryDirectory() as d, \
                mock.patch.object(host.paths, 'STATE_DIR', d), \
                mock.patch.object(host, '_ufw_on', return_value=on), \
                mock.patch.object(tunnel, 'ask_root', ask):
            for port in there:
                open(host._ufw_note(port), 'w', encoding='ascii').close()
            ok, _ = host.change_firewall(*args[:2], **args[2])
            return ok, said, sorted(os.listdir(d))

    def test_moving_to_another_port(self):
        self.assertEqual(
            self.asked([8877], 'add', 9000, {'drop': 8877}),
            (True, [('ufw-add', 9000), ('ufw-remove', 8877)], ['ufw-9000']))

    def test_the_old_rule_stays_when_the_new_is_refused(self):
        self.assertEqual(
            self.asked([8877], 'add', 9000, {'drop': 8877}, no=[('ufw-add', 9000)]),
            (False, [('ufw-add', 9000)], ['ufw-8877']))

    def test_nothing_is_asked_with_ufw_off(self):
        self.assertEqual(self.asked([], 'add', 9000, {'drop': 8877}, on=False),
                         (True, [], []))


class Wording(unittest.TestCase):
    """Every sentence replaced is still in the source, and none is missed."""

    def read(self, *parts):
        with open(os.path.join(HERE, *parts), encoding='utf-8') as f:
            return f.read()

    def test_tables(self):
        import re
        self.assertIn('src="clicks.js"', wording.page(self.read('ui', 'index.html')))
        js = wording.swap(self.read('ui', 'app.js'), wording.APP_JS, 'app.js')
        for name, table in wording.FRAMES.items():
            out = wording.swap(self.read('ui', name), table, name)
            if name.endswith('.js'):
                self.assertIn('relayFrames.next(', out)
            for part in re.findall(r'(?:src|href)="([\w.]+)"', out):
                self.assertTrue(any(os.path.exists(os.path.join(HERE, *at, part))
                                    for at in (('ui',), ('lin', 'ui'))), part)
        for name, table in wording.PYTHON.items():
            compile(wording.swap(self.read(name), table, name), name, 'exec')
        js = re.sub(r'/\*.*?\*/', '', js, flags=re.S)
        left = [line for line in js.splitlines()
                if 'Windows' in re.sub(r'(^|\s)//.*', '', line)]
        # The lock's and the timed sweep's, which linux.css hides, and the kind
        # of a device let in to share, which may well be a Windows PC.
        self.assertTrue(all('Asking Windows for approval' in line
                            or 'Waiting for Windows to allow' in line
                            or "'Windows PC'" in line or 'g.kind' in line
                            for line in left), left)


if __name__ == '__main__':
    unittest.main()
