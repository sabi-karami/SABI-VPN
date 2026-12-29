"""What "Report a problem" puts in a public issue - and above all what it does
not.

    python app/report-test.py
"""
import os
import sys
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import report                                                # noqa: E402

failed = []


def check(name, got, want=True):
    ok = got == want
    print(f'  {"ok  " if ok else "FAIL"}  {name}')
    if not ok:
        print(f'          got  {got!r}\n          want {want!r}')
        failed.append(name)


SETTINGS = {
    'routeWith': 'tun', 'killSwitch': True, 'webrtcGuard': False,
    'relayOn': True, 'relayHost': 'my-own-box.example', 'relayPassword': 'hunter2222',
    'relaySs': {'method': 'aes-128-gcm', 'password': 'c2VjcmV0', 'port': 8388},
    'lanSharePassword': 'share-me-not', 'pinFolder': r'C:\Users\sara\vpn',
    'favourites': ['de/berlin'],
}
ROSTER = [{'provider': 'surfshark', 'username': 'Zx81Spectrum', 'label': 'Saras plan',
           'password': 'sealed-blob-text', 'id': 'a1'}]
ERRORS = '''2026-12-10 00:51:43 'file:de-ber.prod.surfshark.com_tcp_193.176.86.91.ovpn'
Traceback (most recent call last):
  File "C:\\Users\\sara\\SABI-VPN\\engine.py", line 2199, in find_exit
    raise RuntimeError(f'all-refused: {said}')
RuntimeError: all-refused: 1 blocked on this PC
  de-ber.prod.surfshark.com_tcp_193.176.86.91.ovpn: [WinError 10013] An attempt was made

2026-12-11 12:00:00 'file:Saras home box.ovpn'
Traceback (most recent call last):
  File "engine.py", line 1, in connect
RuntimeError: relay-down: my-own-box.example did not answer Zx81Spectrum
'''
LOG = '\n'.join(
    ['2026-12-10 00:58:41  FAIL  socks5 5.202.6.163:21114: [WinError 10013] An attempt'] * 5
    + ['2026-12-10 00:59:41  FAIL  socks5 5.202.6.163:21114: [WinError 10013] An attempt (40 more like it)',
       '2026-12-10 01:00:00  FAIL  CONNECT private-clinic.example.org:443: timed out',
       '2026-12-10 01:00:01  FAIL  CONNECT nas:445: timed out',
       '2026-12-10 01:00:02  FAIL  GET http://news.example.net/a?q=words: timed out',
       '2026-12-10 01:00:03  WARN  sara@example.com said eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9xx',
       '2026-12-10 01:00:04  WARN  could not reach [2a02:4780:f:1::5]:443 or fe80::1'])

print('the text')
hide = report.secrets_in(SETTINGS) | report.secrets_in(ROSTER)
os.environ['USERNAME'] = 'sara'
text = report.build('0.4.5', 'Windows 10.0.26300', SETTINGS,
                    split={'mode': 'off', 'iran': True, 'domains': ['bank.example']},
                    providers=['surfshark'], errors=ERRORS, log=LOG, secrets=hide)
low = text.lower()
for private in ('my-own-box', 'hunter2222', 'c2vjcmv0', 'share-me-not', 'zx81', 'saras',
                'sara', 'sealed-blob', '193.176', '5.202.6', 'clinic', 'nas:445',
                'news.example', 'words', 'eyjhb', '2a02', 'fe80', 'bank.example'):
    check(f'{private} is not in it', private in low, False)
for kept in ('SABI-VPN 0.4.5, Windows 10.0.26300', 'routeWith: tun', 'webrtcGuard: off',
             'Iranian sites on, 0 programs, 1 sites', 'Accounts: surfshark',
             'de-ber Surfshark: all-refused: 1 blocked on this PC',
             '[WinError 10013]', 'one server: relay-down',
             '45x  FAIL socks5 <site>:21114', 'CONNECT <site>:443: timed out'):
    check(f'"{kept}" is', kept in text)

print('the same on Linux')
os.environ.update(USERNAME='', USER='leila')
text = report.build('0.4.7', 'Ubuntu 24.04.5 LTS, ubuntu:GNOME, wayland', SETTINGS,
                    providers=['proton'], log=(
                        '2026-12-10 01:00:00  FAIL  /home/leila/.local/share/SABI-VPN/x.json: gone\n'
                        '2026-12-10 01:00:01  FAIL  nl-ams.pv.4445.node-nl-07.protonvpn.net_62.0.0.1.ovpn: '
                        'timed out for leila'))
for private in ('leila', 'node-nl', '62.0.0.1'):
    check(f'{private} is not in it', private in text.lower(), False)
for kept in ('SABI-VPN 0.4.7, Ubuntu 24.04.5 LTS, ubuntu:GNOME, wayland',
             'FAIL <home>/.local/share/SABI-VPN/', 'nl-ams Proton VPN: timed out'):
    check(f'"{kept}" is', kept in text)
check('what this runs on is said', all(report.system()))

print('the address')
url, paste = report.issue_url('Problem report', 'short\nand & odd? #1')
got = urllib.parse.parse_qs(urllib.parse.urlsplit(url).query)
check('a short one goes in the address whole', (got['body'], paste),
      (['short\nand & odd? #1'], False))
check('to this project', url.startswith('https://github.com/sabi-karami/SABI-VPN/issues/new?'))
url, paste = report.issue_url('Problem report', 'x' * 5000)
check('a long one is pasted, and the form says so',
      (paste, len(url) < report.URL_MAX, 'Ctrl%2BV' in url), (True, True, True))
check('nothing to report still makes a text',
      'Last failed connects' in report.build('dev', 'Windows', {}))

print()
if failed:
    print('failed: ' + ', '.join(failed))
    raise SystemExit(1)
print('all pass')
