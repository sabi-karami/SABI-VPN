"""What can be checked about Surfshark's sign-in without signing in.

    python app/surfshark-login-test.py

The sign-in itself is a person on Surfshark's own page, so it is not in here.
What is checked is everything around it, against a stubbed API and a stubbed
window: what each answer means, that a code which runs out is replaced without
disturbing somebody who is typing, and that what is kept is the service
credential and nothing else.
"""

import os
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

STATE = tempfile.TemporaryDirectory()

import accounts                                              # noqa: E402
import surfshark as ss                                       # noqa: E402
import surfsharkwindow as sw                                 # noqa: E402

PASS, FAIL = [], []


def check(name, ok, detail=''):
    (PASS if ok else FAIL).append(name)
    print(f"  [{' ok ' if ok else 'FAIL'}] {name}"
          + (f'  ({detail})' if detail and not ok else ''))


class Api:
    """Surfshark's API, by path: each a list of answers, the last repeated."""

    def __init__(self, **said):
        self.said = {k: list(v) for k, v in said.items()}
        self.asked = []

    def __call__(self, method, path, body=None, token=None, timeout=15):
        name = path.rsplit('/', 1)[-1]
        self.asked.append((name, body, token))
        left = self.said[name]
        got = left.pop(0) if len(left) > 1 else left[0]
        if isinstance(got, Exception):
            raise got
        return got

    def names(self):
        return [a[0] for a in self.asked]


CODE = (200, {'code': 'AB12CD', 'hash': 'h' * 64, 'expiresAfter': 300})
ME = (200, {'email': 'a@example.test',
            'serviceCredentials': {'username': 'svc', 'password': 'pw'}})


def raises(kind, call):
    try:
        call()
    except kind as e:
        return str(e) or kind.__name__
    return None


class FakeWindow:
    """A window that stays open for `looks` looks, then is shut."""
    made = []

    def __init__(self, url, port=None):
        self.urls, self.looks, self.closed = [url], FakeWindow.looks, False
        FakeWindow.made.append(self)

    def is_open(self):
        if self.closed:
            return False
        self.looks -= 1
        return self.looks >= 0

    def renew(self, url):
        self.urls.append(url)

    def wait(self):
        return dict(FakeWindow.answer)

    def close(self):
        self.closed = True


def sign_in(api, looks=99, answer=None, then=None):
    """One run of the app's own half, against the stubs."""
    import main
    app = main.Api.__new__(main.Api)
    app._ss_signing, app._ss_pending = False, None
    app._relay_port = lambda: None
    app._write_active = lambda account: None
    app._sync_providers = lambda: None
    FakeWindow.made, FakeWindow.looks = [], looks
    FakeWindow.answer = answer or {}
    opened = []
    app._ss_in_browser = lambda pending: opened.append(pending['url'])
    keep = ss._ask, ss.POLL_EVERY, sw.Window
    ss._ask, ss.POLL_EVERY, sw.Window = api, 0, FakeWindow
    try:
        got = app.surfsharkSignIn('')
        after = then(app) if then else None
    finally:
        ss._ask, ss.POLL_EVERY, sw.Window = keep
    return got, FakeWindow.made, opened, after, app


def main_():
    accounts.STORE = os.path.join(STATE.name, 'accounts.json')
    real = ss._ask

    print('what each answer means')
    ss._ask = Api(create=[CODE])
    pending = ss.begin_login()
    check('the page is Surfshark\'s, with the code in it',
          pending['url'] == 'https://surfshark.com/login-code?login-code=AB12CD')
    check('the hash that collects the sign-in is not in the address',
          pending['hash'] not in pending['url'])
    check('and it knows when the code runs out',
          290 < pending['expires'] - time.monotonic() < 300.01)
    for name, answer, want in (
            ('404 is not yet', (404, {}), None),
            ('200 is a token', (200, {'token': 't'}), {'token': 't', 'otp': False}),
            ('423 is a token that wants a code', (423, {'token': 't'}),
             {'token': 't', 'otp': True})):
        ss._ask = Api(remote=[answer])
        check(name, ss.check_login(pending) == want)
    ss._ask = Api(remote=[(400, {'message': 'no'})])
    check('400 is final', raises(ss.Refused, lambda: ss.check_login(pending)))
    ss._ask = Api(remote=[(503, {})])
    check('503 is worth another look',
          raises(ss.ApiError, lambda: ss.check_login(pending))
          and not isinstance(_caught(lambda: ss.check_login(pending)), ss.Refused))
    ss._ask = Api(me=[(200, {'email': 'a@example.test'})], logout=[(204, {})])
    check('no plan says so', 'plan' in (raises(ss.ApiError, lambda: ss.complete('t')) or ''))
    check('and the token is signed out all the same', ss._ask.names()[-1] == 'logout')
    ss._ask = real

    print('when the window moves to a new code')
    old, new = pending['url'], ss.LOGIN_PAGE + 'NEW999'
    page = 'https://my.surfshark.com/account/login-code?code=AB12CD'
    check('on the code page, with a code that ran out', sw.should_reload(page, new, old))
    check('not while signing in', not sw.should_reload(
        'https://my.surfshark.com/auth/login?code=AB12CD&referrer=%2Faccount%2Flogin-code', new, old))
    check('not twice for one code', not sw.should_reload(page, new, new))
    check('not when the page already has it', not sw.should_reload(
        'https://my.surfshark.com/account/login-code?code=NEW999', new, old))
    check('not with no new code', not sw.should_reload(page, '', old))

    print('past the login')
    check('the code page and the dashboard are', sw.signed_in_at(page)
          and sw.signed_in_at('https://my.surfshark.com/home/dashboard'))
    check('the login is not', not sw.signed_in_at(
        'https://my.surfshark.com/auth/login?referrer=%2Faccount%2Flogin-code'))
    check('nor another site', not sw.signed_in_at('https://my.surfshark.com.example.test/account/x')
          and not sw.signed_in_at('') and not sw.signed_in_at(None))
    check('the hash is read, unquoted', sw.hash_in('{"hash":"a%3D"}') == 'a=')
    check('and nothing else is one', [sw.hash_in(x) for x in (None, '', '{}', 'null', '{"hash":null}', 'x')] == [''] * 6)
    check('the window fits a small screen', sw.size_for(720) == (1060, 630) and sw.size_for(2000) == sw.SIZE)

    print('the whole of it')
    api = Api(create=[CODE], remote=[(200, {'token': 't'})], me=[ME], logout=[(204, {})])
    got, *_ = sign_in(api, looks=0, answer={'hash': 'linked'})
    asked = [b['hash'] for n, b, _ in api.asked if n == 'remote']
    check('signing in is enough, no code approved', got.get('ok') and asked == ['linked'], (got, asked))
    api = Api(create=[CODE], remote=[ss.ApiError('dropped'), (200, {'token': 't'})], me=[ME], logout=[(204, {})])
    got, *_ = sign_in(api, looks=0, answer={'hash': 'linked'})
    check('and a dropped request after it is asked again', got.get('ok'), got)
    got, *_ = sign_in(Api(create=[CODE], remote=[ss.ApiError('dropped')]), looks=0)
    check('but not for ever', 'dropped' in got.get('error', ''), got)
    api = Api(create=[CODE], remote=[(404, {}), ss.ApiError('a dropped line'),
                                     (200, {'token': 't'})],
              me=[ME], logout=[(204, {})])
    got, windows, _, _, app = sign_in(api)
    check('signed in, past a request that was dropped', got.get('ok'), got)
    check('named by the email', got.get('label') == 'a@example.test', got)
    check('the window is closed for them', windows[0].closed)
    check('the token is signed out', api.names()[-1] == 'logout')
    row = accounts.active(accounts.SURFSHARK)
    kept = accounts.secrets(row['id'])
    check('what is kept is the service credential',
          (kept['username'], kept['password'], kept['session']) == ('svc', 'pw', None))
    accounts.put(accounts.SURFSHARK, 'pasted', 'svc', password='old')
    sign_in(Api(create=[CODE], remote=[(200, {'token': 't'})], me=[ME], logout=[(204, {})]))
    mine = [a for a in accounts.load()['accounts'] if a['provider'] == accounts.SURFSHARK]
    check('an account that was pasted before is corrected, not doubled',
          len(mine) == 1 and accounts.secrets(mine[0]['id'])['password'] == 'pw')

    got, *_ = sign_in(Api(create=[CODE], remote=[(404, {})]), looks=2)
    check('closing the window is a cancel', got.get('cancelled'), got)
    check('and another can be opened after it', not app._ss_signing)
    got, *_ = sign_in(Api(create=[CODE], remote=[(404, {}), (200, {'token': 't'})],
                          me=[ME], logout=[(204, {})]), looks=1)
    check('approved and closed at once still counts', got.get('ok'), got)
    got, *_ = sign_in(Api(create=[CODE], remote=[(400, {'message': 'no'})]))
    check('a refusal ends it', not got['ok'] and '400' in got['error'], got)

    spent = (200, {**CODE[1], 'expiresAfter': -1})
    fresh = (200, {'code': 'NEW999', 'hash': 'n' * 64, 'expiresAfter': 300})
    api = Api(create=[spent, fresh], remote=[(404, {}), (200, {'token': 't'})],
              me=[ME], logout=[(204, {})])
    got, windows, *_ = sign_in(api)
    asked = [b['hash'][0] for n, b, _ in api.asked if n == 'remote']
    check('a code that ran out is replaced, and the new one asked about',
          got.get('ok') and asked == ['h', 'n'] and windows[0].urls[-1].endswith('NEW999'),
          (got, asked, windows[0].urls))

    got, _, opened, *_ = sign_in(
        Api(create=[CODE], remote=[(404, {}), (200, {'token': 't'})], me=[ME],
            logout=[(204, {})]), looks=0, answer={'unavailable': 'no WebView2'})
    check('with no window the browser does it, nothing pasted',
          got.get('ok') and opened == [pending['url']], (got, opened))

    print('two-factor')
    api = Api(create=[CODE], remote=[(423, {'token': 't2'})],
              activate=[(400, {'message': 'bad otp'}), (200, {})],
              me=[ME], logout=[(204, {})])
    got, _, _, after, app = sign_in(
        api, then=lambda a: (a.surfsharkCode('000 000'), a.surfsharkCode('123 456')))
    check('the code is asked for', got.get('need2fa') and not got['ok'], got)
    check('a wrong one is asked for again', after[0].get('bad2fa'), after)
    check('the right one finishes it', after[1].get('ok'), after)
    sent = [(b['otp'], t) for n, b, t in api.asked if n == 'activate']
    check('sent without the space, with the token', sent == [('000000', 't2'), ('123456', 't2')], sent)
    check('nothing is left waiting', app._ss_pending is None)

    print(f'\n{len(PASS)} passed, {len(FAIL)} failed')
    return 1 if FAIL else 0


def _caught(call):
    try:
        call()
    except Exception as e:
        return e
    return None


if __name__ == '__main__':
    sys.exit(main_())
