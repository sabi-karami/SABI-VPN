"""What can be checked about Proton VPN without a Proton account.

    python app/proton-test.py

Checked against a stubbed network, with a server of its own that works the
password proof out from the other side:

  The sign-in: the password never sent, a modulus Proton did not sign refused
  before it is used, what the captcha, the code and a wrong password each
  lead to, and a sign-in that comes to nothing ended at Proton.

  The session: sealed on disk, its tokens replaced everywhere at once when
  Proton replaces them, one per account, and ended when the account goes.

  The credential: bought before it ends and not before, and what happens when
  Proton says 401, 429 or that the session is over.

  The fleet: only what the plan opens, at the port each exit is on.

  The worker: Basic, both lines read again when they change, the name sent.
"""

import base64
import hashlib
import json
import os
import sys
import socket
import tempfile
import threading
import time
import types

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import accounts                                              # noqa: E402
import engine                                                # noqa: E402
import main as window                                        # noqa: E402
import nordwindow                                            # noqa: E402
import paths                                                 # noqa: E402
import proton as pv                                          # noqa: E402
import protonsrp as srp                                      # noqa: E402
import protonwindow                                          # noqa: E402
import upstream                                              # noqa: E402

px = engine.px
PASS, FAIL = [], []

# One of the moduli Proton hands to anybody who asks to sign in, as signed.
MODULUS = '''-----BEGIN PGP SIGNED MESSAGE-----
Hash: SHA256

U9FCAwsjLrmGL4kTDiN4KAcE+t3g71UpItQZI84hmmqGRXOIC6KJgB4KZGgTjC9DLgp9xKHLTB1IDQ0yH8zD6nn9tQNS0KJK4yuvsxSr6pRFBjhJ1gb0lk3PW/d4PDFkrAIVcGPKPCzE9pMmOu79cJ9B2G15Adm4zpCY0Wd+LH+uPGPuBiO1RJmYiatwg0ac80KV/hnebw4Ag6vbCOg9AsFkAAJSS8vE4NqeK7ziaDdgKOqKognajPgXvyiyAG4EioDGaD2t74m2VZvJsXS9OI/eEXGmL0v5FVCEWr2RO3g0qETLEv6hqUtlC+MCpVgn7jgTGHq4rIapGnvqtYy+qg==
-----BEGIN PGP SIGNATURE-----
Version: ProtonMail
Comment: https://protonmail.com

wl4EARYIABAFAlwB1j4JEDUFhcTpUY8mAAAHugD9GIC2usTLTFpUCZ695nB8
JGVQEqpTXjQF9ibU0Loq4nABAM1nVoDvdyoIN/s+g2HgpTrQZx/web0AIxpa
IpH5ZUEJ
=dhFT
-----END PGP SIGNATURE-----'''
NAME, SECRET, SALT = 'a@proton.me', 'corr\u00e9ct horse', b'0123456789'


def check(name, ok, detail=''):
    (PASS if ok else FAIL).append(name)
    print(f"  [{' ok ' if ok else 'FAIL'}] {name}" + (f'  ({detail})' if detail and not ok else ''))


def raises(fn, *a, **k):
    try:
        fn(*a, **k)
    except RuntimeError as e:
        return e
    return None


class Proton:
    """The API, as far as this app talks to it."""

    def __init__(self):
        self.calls, self.access, self.refresh = [], 'a0', 'r0'
        self.n = self.passes = 0
        self.answer = {}            # path -> (status, body, headers), once
        self.tier, self.title, self.logicals = 2, 'VPN Plus', []
        self.human = self.two = 0           # what a sign-in still has to pass
        self.bodies, self.n_in = [], 0

    def __call__(self, path, method='GET', body=None, headers=None, timeout=0):
        name = path.split('?')[0]
        self.calls.append((method, name))
        self.last = headers or {}
        if body:
            self.bodies.append(json.dumps(body))
        if name in self.answer:
            status, got, head = self.answer.pop(name)
            return status, head, json.dumps(got).encode()
        if name == 'auth/info':
            n = self.n_ = int.from_bytes(srp.open_modulus(MODULUS), 'little')
            x = srp._num(srp._hash_password(SECRET, SALT, srp._raw(n)))
            k = srp._num(srp._hash(srp._raw(2) + srp._raw(n))) % n
            self.v, self.b = pow(2, x, n), 0xabcdef << 1000
            self.big_b = (k * self.v + pow(2, self.b, n)) % n
            return self.ok({'Version': 4, 'Modulus': MODULUS, 'SRPSession': 'srp',
                            'Salt': base64.b64encode(SALT).decode(),
                            'ServerEphemeral': base64.b64encode(
                                srp._raw(self.big_b)).decode()})
        if name == 'auth' and method == 'POST':
            if self.last.get('x-pm-human-verification-token') == 'old':
                # As Proton refused one: with no new captcha beside it.
                return 422, {}, json.dumps({'Code': 12087, 'Details': {},
                                            'Error': 'Invalid token'}).encode()
            if self.human and self.last.get('x-pm-human-verification-token') != 'solved':
                return 422, {}, json.dumps({'Code': 9001, 'Error': 'CAPTCHA', 'Details': {
                    'HumanVerificationToken': 'hv', 'HumanVerificationMethods': ['captcha'],
                    'WebUrl': 'https://verify.proton.me/?methods=captcha&token=hv'}}).encode()
            a = base64.b64decode(body['ClientEphemeral'])
            u = srp._num(srp._hash(a + srp._raw(self.big_b)))
            s = srp._raw(pow(srp._num(a) * pow(self.v, u, self.n_), self.b, self.n_))
            proof = srp._hash(a + srp._raw(self.big_b) + s)
            if base64.b64encode(proof).decode() != body['ClientProof']:
                return 422, {}, b'{"Code":8002,"Error":"Incorrect login credentials"}'
            self.n_in += 1
            return self.ok({'UID': f'uid{self.n_in}', 'AccessToken': self.access,
                            'RefreshToken': self.refresh,
                            '2FA': {'Enabled': self.two}, 'ServerProof':
                            base64.b64encode(srp._hash(a + proof + s)).decode()})
        if name == 'auth/2fa':
            return self.ok({}) if body['TwoFactorCode'] == '123456' else \
                (422, {}, b'{"Code":8002,"Error":"Incorrect code"}')
        if name == 'auth' and method == 'DELETE':
            return self.ok({})
        if name == 'auth/refresh':
            if body['RefreshToken'] != self.refresh:
                return 422, {}, b'{"Code":10013,"Error":"Invalid refresh token"}'
            self.n += 1
            self.access, self.refresh = f'a{self.n}', f'r{self.n}'
            return self.ok({'AccessToken': self.access,
                            'RefreshToken': self.refresh})
        if self.last.get('Authorization') != f'Bearer {self.access}':
            return 401, {}, b'{"Code":401,"Error":"Invalid access token"}'
        if name == 'vpn/v2':
            return self.ok({'VPN': {'MaxTier': self.tier, 'PlanTitle': self.title}})
        if name == 'core/v4/users':
            return self.ok({'User': {'Email': 'a@proton.me', 'Name': 'a'}})
        if name == 'vpn/v1/browser/token':
            self.passes += 1
            return self.ok({'Username': f'user{self.passes}',
                            'Password': f'pass{self.passes}', 'Expire': 1200})
        if name == 'vpn/v2/logicals':
            return self.ok({'LogicalServers': self.logicals})
        return self.ok({})

    @staticmethod
    def ok(got):
        return 200, {}, json.dumps({'Code': 1000, **got}).encode()

    def count(self, name):
        return sum(1 for _m, n in self.calls if n == name)


def server(node, label='0', ip='62.112.9.1', **over):
    return {'Domain': f'{node}.protonvpn.net', 'EntryIP': ip, 'ExitIP': '1.1.1.1',
            'Label': label, 'Status': 1, **over}


def logical(country, city, *servers, tier=2, features=0, name='X#1'):
    return {'Name': name, 'ExitCountry': country, 'City': city, 'Tier': tier,
            'Features': features, 'Servers': list(servers)}


def lines():
    with open(pv.AUTH_FILE, encoding='utf-8') as f:
        return f.read().split('\n')[:2]


def sign_in(name=NAME, secret=SECRET):
    login = pv.Login(name, secret)
    return login.submit() == 'done' and login.finish()


def main():
    print('the captcha')
    # On Linux it is not a process of its own: app/lin/captcha.py, lin-test.
    if not sys.platform.startswith('linux'):
        told = protonwindow.target('https://x', 77, [1.4, 2.6, 300, 400])
        check('where it goes, as one argument', json.loads(told)
              == {'url': 'https://x', 'host': 77, 'rect': [1, 3, 300, 400]}, told)
        argv = nordwindow.command(told, 8877, 'out', 'prof', protonwindow.FLAG)
        check('its own flag on the command line',
              argv[-5:] == [protonwindow.FLAG, told, '8877', 'out', 'prof'])
    check('only a page of Proton\'s is ever opened',
          pv._captcha_page({'WebUrl': 'https://verify.proton.me.evil.com/?a',
                            'HumanVerificationToken': 'a&b'})
          == 'https://verify.proton.me/?methods=captcha&token=a%26b&embed=true'
          and pv._captcha_page({}) == '')

    print('the way out')
    listener = socket.create_server(('127.0.0.1', 0))
    port, heard = listener.getsockname()[1], []

    def relay():
        conn, _ = listener.accept()
        with conn:
            heard.append(conn.recv(4096).split(b'\r\n')[0])
            conn.sendall(b'HTTP/1.1 502 No\r\nContent-Length: 0\r\n\r\n')
    threading.Thread(target=relay, daemon=True).start()
    every, port_was = upstream.openers, upstream._relay['port_of']
    upstream.relay_through(lambda: port)
    # The first way only: the test is not to go on to the line itself.
    upstream.openers = lambda: every()[:1]
    try:
        e = raises(pv.Login(NAME, SECRET).submit)
    finally:
        upstream.openers = every
        upstream.relay_through(port_was)
        listener.close()
    check('connected, the sign-in goes through SABI-VPN',
          heard == [b'CONNECT account.proton.me:443 HTTP/1.0']
          or heard == [b'CONNECT account.proton.me:443 HTTP/1.1'], (heard, e))
    app = window.Api.__new__(window.Api)
    app._engine = types.SimpleNamespace(port=port, running=lambda: True)
    app._hwnd, app._pv_window = lambda: 0, None
    app._pv_pending = (pv.Login(NAME, SECRET), '')
    opened, was = [], protonwindow.Window
    protonwindow.Window = lambda told, through: opened.append(through) or \
        types.SimpleNamespace(wait=dict)
    app.protonCaptcha([0, 0, 1, 1])
    protonwindow.Window = was
    check('and so does the captcha\'s page', opened == [port], opened)

    print('the proof')
    check('a modulus Proton signed opens', len(srp.open_modulus(MODULUS)) == 256)
    at = MODULUS.index('\n\n') + 40
    bad = MODULUS[:at] + ('A' if MODULUS[at] != 'A' else 'B') + MODULUS[at + 1:]
    for what, text in (('one letter off', bad), ('no signature', 'x'), ('nothing', '')):
        try:
            srp.open_modulus(text)
            check(f'{what}: refused', False)
        except srp.SrpError:
            check(f'{what}: refused', True)
    # RFC 8032, 7.1, test 2.
    key = bytes.fromhex('3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c')
    sig = bytes.fromhex('92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da'
                        '085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00')
    check('Ed25519 as the RFC has it', srp.ed25519_ok(key, b'\x72', sig)
          and not srp.ed25519_ok(key, b'\x73', sig))

    with tempfile.TemporaryDirectory() as tmp:
        pv.AUTH_FILE = os.path.join(tmp, '.proton-auth')
        pv.ACCOUNT_FILE = os.path.join(tmp, '.proton-account')
        pv.STATE_PATH = os.path.join(tmp, 'state.json')
        pv.META_PATH = os.path.join(tmp, 'meta.json')
        pv.windscribe._lock_down = lambda path: True         # no icacls in a test
        api = pv._request = Proton()

        print('the sign-in')
        check('nobody signed in: the word the page knows',
              str(raises(pv.ensure_pass)) == 'no-proton-credentials')
        got = sign_in()
        check('a password becomes a session, with who and what plan',
              got == {'uid': 'uid1', 'email': 'a@proton.me', 'tier': 2,
                      'plan': 'VPN Plus'}, got)
        sent = ' '.join(api.bodies)
        check('the password itself was never sent',
              SECRET not in sent and json.dumps(SECRET)[1:-1] not in sent
              and hashlib.sha1(SECRET.encode()).hexdigest() not in sent)
        check('asked for as what this is, a program not of Proton\'s',
              pv.load_session('uid1')['app'] == pv.SIGN_IN_AS == 'Other'
              and api.last['x-pm-appversion'] == 'Other', api.last)
        api.answer['vpn/v2'] = (403, {'Code': 403, 'Error': 'No'}, {})
        check('one with no VPN to it is an error', raises(sign_in))
        for _ in range(50):
            if ('DELETE', 'auth') in api.calls:
                break
            time.sleep(0.02)
        check('...and its session is ended and not kept',
              ('DELETE', 'auth') in api.calls and pv.load_session('uid2') is None)
        check('signed in is not in use until it is told so', not pv.have_credentials())
        e = raises(sign_in, secret='wrong')
        check('a wrong password says so', e and 'did not accept' in str(e), e)

        api.human = 1
        login = pv.Login(NAME, SECRET)
        check('a captcha is asked for, on Proton\'s page', login.submit() == 'captcha'
              and login.captcha
              == 'https://verify.proton.me/?methods=captcha&token=hv&embed=true',
              login.captcha)
        check('the password is not kept while it is solved', login._password is None)
        check('one that ran out is answered with another', login.submit('old') == 'captcha')
        infos = api.count('auth/info')
        check('solved: the same proof goes through', login.submit('solved') == 'done'
              and api.count('auth/info') == infos)
        login.drop()
        api.human, api.two = 0, 1
        login = pv.Login(NAME, SECRET)
        check('two-factor: the code is asked for', login.submit() == 'code')
        e = raises(login.code, '000000')
        check('a wrong one can be typed again', e and 'not accepted' in str(e)
              and e.code == pv.WRONG_LOGIN, e)
        check('and the right one goes on', login.code('123456') == 'done')
        login.drop()

        app = window.Api.__new__(window.Api)
        app._pv_window, app._pv_pending = None, None
        app._pv_finish = lambda got, label: {'ok': True, 'plan': got['plan'], 'label': label}
        got = app.protonSignIn('mine', NAME, SECRET)
        check('the app: the password, then a code', got.get('need2fa') and not got['ok'], got)
        got = app.protonCode('000 000')
        check('a wrong one is asked for again', got.get('need2fa') and app._pv_pending, got)
        real, proton_ask = pv._request, []

        def dropped(*a, **k):
            proton_ask.append(a)
            raise pv.ApiError('Could not reach Proton')
        pv._request = dropped
        got = app.protonCode('123456')
        pv._request = real
        check('a dropped line does not end the sign-in',
              proton_ask and got.get('need2fa') and app._pv_pending, got)
        got = app.protonCode('123 456')
        check('and the right one signs in', got == {'ok': True, 'plan': 'VPN Plus',
                                                    'label': 'mine'}, got)
        app.protonSignIn('', NAME, SECRET)
        api.answer['auth/2fa'] = (401, {'Code': 401, 'Error': 'Invalid access token'}, {})
        got = app.protonCode('123456')
        check('a sign-in Proton has ended starts over',
              not got['need2fa'] and app._pv_pending is None, got)

        api.two = 2
        e = raises(pv.Login(NAME, SECRET).submit)
        check('only a security key: said, with the way out',
              e and 'authenticator app' in str(e), e)
        api.two = 0
        api.answer['auth'] = (200, {'Code': 1000, 'UID': 'x', 'AccessToken': 'x',
                                    'RefreshToken': 'x', 'ServerProof': 'AAAA'}, {})
        e = raises(sign_in)
        check('a server that cannot prove itself is refused',
              e and 'could not show it is Proton' in str(e), e)

        api.n_in = 1
        api.answer['core/v4/users'] = (403, {'Code': 403}, {})
        got = sign_in()
        check('no name to be had: the one typed', got['uid'] == 'uid2'
              and got['email'] == NAME, got)

        print('the credential')
        pv.activate('uid1')
        check('two lines, username then password, as every provider',
              lines() == ['user1', 'pass1'], lines())
        check('asked for as the extension, the only one it is given to',
              api.last['x-pm-appversion'] == pv.APP_VERSION and api.last['x-pm-uid'] == 'uid1'
              and api.last['x-pm-max-tier'] == '2', api.last)
        if os.name == 'nt':
            raw = open(pv.ACCOUNT_FILE, encoding='utf-8').read()
            check('the session is sealed on disk',
                  '"r0"' not in raw and 'refresh' not in raw)
        pv.ensure_pass()
        check('one with time left is not bought again', api.passes == 1)
        pv.ensure_pass(margin=1300)
        check('one about to end is', lines() == ['user2', 'pass2'], lines())

        api.access = 'gone'                                 # the day is over
        pv.ensure_pass(force=True)
        check('401: new tokens, then the credential again',
              lines() == ['user3', 'pass3'] and api.n == 1, (lines(), api.n))
        check('...and the new refresh token is the one kept',
              pv.load_session('uid1')['refresh'] == 'r1')
        api.access = 'gone'
        pv.ensure_pass(force=True)
        check('so the next renewal works too', api.n == 2 and lines()[0] == 'user4')

        api.answer['vpn/v1/browser/token'] = (429, {'Code': 429, 'Error': 'Slow'},
                                              {'Retry-After': '60'})
        st = pv.ensure_pass(margin=1300)
        check('429 with a good one in hand: that one goes on being used',
              st['exp'] > time.time() and lines()[0] == 'user4')
        before = api.count('vpn/v1/browser/token')
        e = raises(pv.ensure_pass, force=True)
        check('...and Proton is not asked again before it said',
              e and 'wait' in str(e) and api.count('vpn/v1/browser/token') == before, e)
        pv._HOLD['until'] = 0

        api.answer['vpn/v2/logicals'] = (400, {'Code': 5003, 'Error': 'Update'}, {})
        e = raises(pv.servers)
        check('an extension version no longer taken says to update SABI-VPN',
              e and 'Update SABI-VPN' in str(e), e)

        print('two accounts')
        api.access, api.refresh = 'b0', 's0'
        sign_in()
        check('adding a spare leaves the one in use alone',
              pv.load_session()['uid'] == 'uid1')
        pv.activate('uid3')
        check('switching buys the other\'s credential',
              pv.state()['uid'] == 'uid3' and pv.load_session()['access'] == 'b0')
        check('and the first one\'s session is still there to go back to',
              pv.load_session('uid1')['refresh'] == 'r2')
        pv.sign_out('uid1')
        check('removing a spare takes only its session',
              pv.load_session('uid1') is None and pv.load_session()['uid'] == 'uid3'
              and os.path.isfile(pv.AUTH_FILE))
        api.answer['auth/refresh'] = (422, {'Code': 10013, 'Error': 'x'}, {})
        api.access = 'gone'
        e = raises(pv.ensure_pass, force=True)
        check('a session Proton ended says to sign in again',
              e and 'Sign in to Proton VPN again' in str(e), e)
        api.access = 'b0'

        print('the fleet')
        api.logicals = [
            logical('NL', 'Amsterdam', server('node-nl-01', '0', '62.0.0.1'),
                    server('node-nl-01', '2', '62.0.0.1'),
                    server('node-nl-02', '1', '62.0.0.2')),
            logical('UK', 'London', server('node-uk-01', '', '62.0.0.3')),
            logical('NL', 'Amsterdam', server('node-nl-90', '0', '62.0.0.9'), tier=0),
            logical('JP', None, server('node-jp-90', '0', '62.0.0.10'), tier=0),
            logical('SG', None, server('node-sg-01', '3', '62.0.0.4')),
            logical('US', 'Dallas', server('node-us-01', ip='62.0.0.5'), tier=3),
            logical('CH', 'Zurich', server('node-ch-01', ip='62.0.0.6'), features=1),
            logical('CH', 'Zurich', server('node-ch-02', ip='62.0.0.7'), features=2),
            logical('CH', 'Zurich', server('node-ch-03', ip='62.0.0.8'), features=32),
            logical('SE', 'Stockholm', server('node-se-01', Status=0),
                    server('node-se-02', ServicesDown=1),
                    {'Domain': 'evil.example.com', 'EntryIP': '1.2.3.4', 'Status': 1}),
        ]
        dest = os.path.join(tmp, 'pinned')
        os.makedirs(dest)
        stale = os.path.join(dest, 'de-ber.pv.4443.node-de-09.protonvpn.net_1.2.3.4.ovpn')
        other = os.path.join(dest, 'de-ber.nv.de1.proxy.nordvpn.com_1.2.3.4.ovpn')
        for p in (stale, other):
            open(p, 'w').write('x')
        out = pv.write_configs(dest)
        names = sorted(n for n in os.listdir(dest) if pv.is_proton(n))
        check('what the plan opens and is up: no free ones, Secure Core, Tor, gateways or strangers',
              names == ['gb-lon.pv.4443.node-uk-01.protonvpn.net_62.0.0.3.ovpn',
                        'nl-ams.pv.4443.node-nl-01.protonvpn.net_62.0.0.1.ovpn',
                        'nl-ams.pv.4444.node-nl-02.protonvpn.net_62.0.0.2.ovpn',
                        'nl-ams.pv.4445.node-nl-01.protonvpn.net_62.0.0.1.ovpn',
                        'sg-sin.pv.4446.node-sg-01.protonvpn.net_62.0.0.4.ovpn'], names)
        check('the stale one is gone, another provider\'s is not',
              out['removed'] == 1 and os.path.exists(other), out)
        check('again: nothing rewritten', pv.write_configs(dest)['written'] == 0)
        check('it is known to be the paid list',
              out['tier'] == pv.PAID == pv.fleet_tier() and pv.suits()
              and pv.plan_of() == {'tier': pv.PAID, 'title': 'VPN Plus'}, pv.plan_of())
        app = types.SimpleNamespace()
        check('refused by a paid account\'s servers: the plan is not why',
              not window.Api._pv_ended(app))
        api.tier, api.title = 0, 'Proton VPN Free'
        check('...and is once it has ended', window.Api._pv_ended(app) and not pv.suits())
        api.access = 'c0'           # the tokens ran out meanwhile
        api.refresh = pv.load_session()['refresh']
        out = pv.write_configs(dest)
        free = sorted(n for n in os.listdir(dest) if pv.is_proton(n))
        check('a free account gets the free servers and only them',
              free == ['jp-jap.pv.4443.node-jp-90.protonvpn.net_62.0.0.10.ovpn',
                       'nl-ams.pv.4443.node-nl-90.protonvpn.net_62.0.0.9.ovpn']
              and out['removed'] == 5, (free, out))
        check('...said as free', out['tier'] == pv.FREE == pv.fleet_tier()
              and pv.suits() and pv.plan_of()['title'] == 'Free', pv.plan_of())
        paid = dict(pv.load_session(), uid='paid1', tier=2, plan='VPN Plus')
        pv._keep_session(paid)
        row = {'provider': accounts.PROTON, 'id': 'x', 'proxy': [None, accounts._seal('paid1')]}
        check('the roster names each account\'s own plan',
              accounts._plan(row)[1:] == ('VPN Plus', None), accounts._plan(row))
        was = accounts.secrets
        accounts.secrets = lambda _id: {'proxy': ('uid', 'paid1')}
        check('a paid account is not raced over the free list',
              window.Api._other_list(app, row) is True)
        accounts.secrets = lambda _id: {'proxy': ('uid', pv.load_session()['uid'])}
        check('...and the free one is', window.Api._other_list(app, row) is False)
        accounts.secrets = was
        api.tier, api.title = 2, 'VPN Plus'
        pv.write_configs(dest)

        two = os.path.join(dest, names[3])
        ip, host = px.read_config(two)
        check('read_config finds the address and the certificate\'s name',
              (ip, host) == ('62.0.0.1', 'node-nl-01.protonvpn.net'), (ip, host))
        check('the port comes from the config', paths.exit_port(host, two) == 4445)
        check('...and is the first one with no config to ask', paths.exit_port(host) == 4443)
        surf = os.path.join(tmp, 's.ovpn')
        open(surf, 'w').write('remote 1.2.3.4 1443\n')
        check('nobody else\'s config decides a port',
              paths.exit_port('x.prod.surfshark.com', surf) == 443
              and paths.exit_port('de1.proxy.nordvpn.com', surf) == 89)
        argv = paths.worker_argv(ip, host, 8877, 'a', exit_at=4445)
        check('the worker is told it', argv[argv.index('--exit-port') + 1] == '4445', argv)
        check('provider and credentials file, from the name',
              engine.provider_of(names[3]) == accounts.PROTON
              and engine.auth_file_of(accounts.PROTON, 'x') == pv.AUTH_FILE)
        m = engine.CONFIG.match(names[3])
        check('country and city, from the name', m and m.group(2, 3) == ('nl', 'ams'))
        check('the notes name the place',
              pv._read_json(pv.META_PATH)['nl-ams.pv.4445.node-nl-01.protonvpn.net']
              ['city'] == 'Amsterdam')
        many = [logical('DE', 'Berlin', *(server(f'node-de-{i:02d}', str(j), f'62.1.0.{i}')
                                          for i in range(6) for j in range(4)))]
        ten = pv.pick(many, 2, 10, 'me')
        check('per city: every machine before a second exit of one',
              len(ten) == 10 and len({s['host'] for s in ten[:6]}) == 6)
        key = [(s['host'], s['port']) for s in ten]
        check('the same ones each time, and others for another account',
              key == [(s['host'], s['port']) for s in pv.pick(many, 2, 10, 'me')]
              and key != [(s['host'], s['port']) for s in pv.pick(many, 2, 10, 'you')])
        check('three a city unless told otherwise, and those are the first of the ten',
              [(s['host'], s['port']) for s in pv.pick(many, 2, salt='me')] == key[:3])
        check('the setting, whatever it holds',
              [pv.clean_per_city(x) for x in (None, 'x', 0, -1, 1, '10', 999)]
              == [3, 3, 3, 3, 1, 10, pv.MAX_PER_CITY])
        real = pv.resolve
        api.logicals = [logical('NL', 'Amsterdam', server('node-nl-01', ip=''),
                                server('node-nl-02', ip=''))]
        pv.resolve = {'node-nl-01.protonvpn.net': '62.0.0.9'}.get
        out = pv.write_configs(dest)
        check('an address the list leaves out is looked up',
              (out['total'], out['unresolved']) == (1, 1), out)
        pv.resolve = real

        print('the worker')
        auth = os.path.join(tmp, 'auth')
        open(auth, 'w').write('u1\np1\n')
        x = px.Exit(ip, 4445, host, 'u1', 'p1')
        basic = lambda s: 'Basic ' + base64.b64encode(s.encode()).decode()  # noqa: E731
        check('Basic, the name sent, plain requests handed on',
              x.authz() == basic('u1:p1') and x.sni and not x.connect_only)
        check('followed, as Firefox\'s is and nobody else\'s',
              x.renewed and px.Exit('1.1.1.1', 1, 'a.fastly-masque.net', 'bearer', 'p').renewed
              and not px.Exit('1.1.1.1', 443, 'x.prod.surfshark.com', 'u', 'p').renewed)
        x.follow = auth
        x.authz()
        open(auth, 'w').write('u2\np2\n')
        os.utime(auth, ns=(time.time_ns() + 5_000_000_000,) * 2)
        x._asked = 0.0
        check('both lines are read again', x.authz() == basic('u2:p2'), x.authz())
        import ssl
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.load_verify_locations(cadata=px.ISRG_ROOTS)
        check('the two ISRG roots load', ctx.cert_store_stats()['x509_ca'] == 2)

        print('the account')
        accounts.STORE = os.path.join(tmp, 'accounts.json')
        a = accounts.put(accounts.PROTON, '', 'a@proton.me', proxy=('uid', 'uid3'))
        b = accounts.put(accounts.PROTON, '', 'b@proton.me', proxy=('uid', 'uid4'))
        check('listed as signed in, the second a spare',
              [r['signedIn'] for r in accounts.listing()] == [True, True]
              and accounts.is_active(a)
              and [s['id'] for s in accounts.spares(accounts.PROTON)] == [b['id']])
        gone = pv.forget()
        check('forget takes the credential, the sessions and the state',
              len(gone) == 3 and not pv.have_credentials(), gone)

    print()
    print(f'{len(PASS)} passed, {len(FAIL)} failed')
    return 1 if FAIL else 0


if __name__ == '__main__':
    sys.exit(main())
