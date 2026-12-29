"""Proton VPN, signed in to the way its own browser extension is.

What it is
----------
Proton's extension does not run a VPN protocol. Each exit is an HTTPS CONNECT
proxy (`node-xx-nn.protonvpn.net`, on 4443 and up), opened with a username and
a password sent as Basic - the same shape as Windscribe's and Surfshark's, so
it is one more fleet of the exits this app already races, tests and carries.
Everything below is read from the extension's published source,
github.com/ProtonVPN/proton-vpn-browser-extension.

Three things differ from the others:

  The credential lasts minutes (twenty asked for, ten given). It is bought from Proton's API and
  bought again before it ends, as Firefox VPN's pass is, and the worker reads
  the file again when it changes (core/ovpn-proxy.py, Exit.follow).

  The port is part of the exit. One machine carries several exits, told apart
  by port (4443 + the server's `Label`), and they can be in different
  countries - so the port is written in the config and read from there
  (paths.exit_port), never assumed.

  The name has to be sent. With no SNI the proxy hangs up during the
  handshake (measured 2026-12-26 on node-ch-02).

How a person signs in
---------------------
With their username and password, in SABI-VPN's own form, as for Windscribe. The
password stays here: what is sent is a proof of it (app/protonsrp.py). Proton
then asks for a captcha (error 9001), which the person solves - its page is
shown inside SABI-VPN's window (app/protonwindow.py), as Proton's own apps show
it - and for a two-factor code when the account has one.

The API takes a password only from clients it knows to have a password box, and
the extension is not one ("Direct authentication is not possible on this
client", 2011). So the sign-in is made as what this is, a program that is not
Proton's (SIGN_IN_AS), and the session it makes is the one used from then on.

That session opens the whole account, not only the VPN: Proton lets nobody but
its own site make the smaller one its extension gets ("only WebAccount can",
2000). It is sealed on disk, asked for nothing but what is in this file, and
ended at Proton when the account is removed here. The mailbox needs the
password as well, and that is not kept.

One request is made as the extension (APP_VERSION): the one for the proxy
credential, which is given to nothing else ("Platform expected to be in
[Browser]", 5003). If Proton stops answering it, that is the line to look at.

What is kept
------------
ACCOUNT_FILE holds a session per account, sealed to this Windows user. It is
the only copy: Proton replaces the refresh token every time it is used, so a
second copy in the roster would be a dead one within the hour. The roster
(app/accounts.py) holds the session's id and nothing that opens anything.
"""

import base64
import binascii
import concurrent.futures
import hashlib
import json
import os
import re
import socket
import ssl
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

import paths
import protonsrp
import upstream
import windscribe

ACCOUNT_URL = 'https://account.proton.me'
API = ACCOUNT_URL + '/api/'

# The extension the proxy credential is asked for as. The API answers 5003 to a version it has
# stopped taking; the current one is in config.ts of the extension's source.
APP_VERSION = 'browser-vpn@1.3.17'
# What Proton's own client library calls itself when it is in no Proton app.
SIGN_IN_AS = 'Other'

# Two lines - username, then password - like every provider's file.
AUTH_FILE = os.path.join(paths.DATA_DIR, '.proton-auth')
# {'active': uid, 'sessions': {uid: sealed}} - what buys the two lines above.
ACCOUNT_FILE = os.path.join(paths.DATA_DIR, '.proton-account')
META_PATH = os.path.join(paths.STATE_DIR, 'proton-meta.json')
STATE_PATH = os.path.join(paths.STATE_DIR, 'proton-state.json')
# Which of Proton's two lists the configs on disk came from.
FLEET_PATH = os.path.join(paths.STATE_DIR, 'proton-fleet.json')
CONFIG_DIR = os.path.join(paths.DATA_DIR, 'pinned')

MARK = '.pv.'
TIMEOUT = 30

# How long a credential is asked for, and how long before its end it is
# replaced. 1200 is what the extension asks for; Proton gave 600 (2026-12-26),
# and what it gave is what is counted.
PASS_SECONDS = 1200
PASS_MARGIN = 240

# Exits written for each city, when nobody has chosen. Proton lists thousands,
# and every one kept is one more a test has to ask: ten a city made it long, so
# it is three, and whoever wants more sets it on Proton's page.
PER_CITY = 3
MAX_PER_CITY = 50


def clean_per_city(value):
    """How many a city keeps, whatever it was handed: 1 to MAX_PER_CITY, and
    the default for anything that is not such a number."""
    try:
        n = int(value)
    except (TypeError, ValueError):
        return PER_CITY
    return min(n, MAX_PER_CITY) if n > 0 else PER_CITY


# What the extension cannot connect to either: Tor servers and the private
# gateways of a business. Secure Core is left out too - its exits enter in
# another country, which this app's one-place-per-exit list cannot say.
SECURE_CORE, TOR, RESTRICTED = 1, 2, 32
LEFT_OUT = SECURE_CORE | TOR | RESTRICTED
# "Only servers up to tier 2 support HTTP proxy" - the extension.
MAX_TIER = 2
# The two lists. They share no server: a free account opens tier 0 and nothing
# else, and a paid one is not given those, which are the crowded ones - the
# extension does not show them to it either.
FREE, PAID = 'free', 'paid'

IS_IPV4 = re.compile(r'^\d{1,3}(?:\.\d{1,3}){3}$')

SESSION_GONE = 10013
HUMAN_NEEDED, HUMAN_REFUSED = 9001, 12087
WRONG_LOGIN = 8002
NEEDS_UPDATE = 5003


class ApiError(RuntimeError):
    """Something between here and Proton said no. `status` is the HTTP
    status, `code` Proton's own number when it gave one."""

    def __init__(self, message, status=0, code=0, retry_after=0, details=None):
        super().__init__(message)
        self.status, self.code = status, code
        self.retry_after = retry_after
        self.details = details if isinstance(details, dict) else {}


# -- talking to Proton -------------------------------------------------------


def _request(path, method='GET', body=None, headers=None, timeout=TIMEOUT):
    """(status, headers, body bytes), by whichever way out answers - see
    upstream.openers. A refusal is an answer and is returned as one; only a
    route that got no answer at all moves on to the next."""
    head = {'Accept': 'application/json', 'x-pm-appversion': APP_VERSION,
            'User-Agent': 'SABI-VPN'}
    head.update(headers or {})
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        head['Content-Type'] = 'application/json'
    trouble = []
    for label, opener in upstream.openers():
        request = urllib.request.Request(API + path, data=data, headers=head,
                                         method=method)
        try:
            with opener(request, timeout=timeout) as response:
                return response.status, dict(response.headers), response.read()
        except urllib.error.HTTPError as e:
            return e.code, dict(e.headers), e.read()
        except (OSError, ssl.SSLError) as e:
            trouble.append(f'{label}: {e}')
    said = 'Could not reach Proton - ' + '; '.join(trouble[:2])
    if not any(t.startswith('through SABI-VPN') for t in trouble):
        said += ('. Connect SABI-VPN first (through any provider), then try '
                 'again - the request will go through it.')
    raise ApiError(said)


def _seconds(value):
    try:
        return max(0, int(value))
    except (TypeError, ValueError):
        return 0


def _call(path, method='GET', body=None, session=None, headers=None,
          timeout=TIMEOUT):
    """One request, answered as Proton's JSON or raised as an ApiError."""
    head = dict(headers or {})
    if session:
        head.setdefault('x-pm-appversion', session.get('app') or APP_VERSION)
        head['x-pm-uid'] = session['uid']
        head['Authorization'] = f"Bearer {session['access']}"
    status, answered, raw = _request(path, method, body, head, timeout)
    try:
        got = json.loads((raw or b'{}').decode('utf-8', 'replace'))
    except ValueError:
        got = {}
    if not isinstance(got, dict):
        got = {}
    if status < 400:
        return got
    code = _seconds(got.get('Code'))
    if code == NEEDS_UPDATE:
        said = ('Proton no longer takes the version of its extension that '
                'SABI-VPN asks as. Update SABI-VPN.')
    else:
        said = str(got.get('Error') or '') or f'Proton answered {status}'
    low = {str(k).lower(): v for k, v in answered.items()}
    raise ApiError(said, status, code, _seconds(low.get('retry-after')),
                   got.get('Details'))


# -- signing in --------------------------------------------------------------


def _captcha_page(details):
    """The page a captcha is solved on, if what was sent is Proton's.

    `embed` is how Proton's own apps open it. Without it the page also hands
    the answer to Proton itself, and the answer is good for one use.
    """
    parts = urllib.parse.urlsplit(str(details.get('WebUrl') or ''))
    if parts.scheme == 'https' and parts.netloc == 'verify.proton.me':
        asked = dict(urllib.parse.parse_qsl(parts.query))
    else:
        asked = {'methods': 'captcha',
                 'token': details.get('HumanVerificationToken')}
    if not asked.get('token'):
        return ''
    return 'https://verify.proton.me/?' + urllib.parse.urlencode(
        {**asked, 'embed': 'true'})


class Login:
    """One sign-in, from a password to a session kept on disk.

    submit() and code() answer with what is wanted next: 'captcha' (solve
    self.captcha, then submit(its token)), 'code' (then code(digits)) or
    'done' (then finish()). The password is not kept, only the proof of it.
    """

    def __init__(self, username, password):
        self.username, self._password = username, password
        self.captcha = ''
        self._proof = self._expected = self._session = None

    def _ask(self, path, body, headers=None, session=None):
        return _call(path, 'POST', body, session=session,
                     headers={'x-pm-appversion': SIGN_IN_AS, **(headers or {})})

    def _prove(self, headers):
        info = self._ask('auth/info', {'Username': self.username}, headers)
        try:
            modulus = protonsrp.open_modulus(info.get('Modulus') or '')
            mine, proof, self._expected = protonsrp.prove(
                self._password, modulus,
                base64.b64decode(info.get('Salt') or ''),
                base64.b64decode(info.get('ServerEphemeral') or ''),
                info.get('Version'))
        except (protonsrp.SrpError, binascii.Error) as e:
            raise ApiError(f'Could not sign in to Proton: {e}')
        self._password = None
        text = lambda raw: base64.b64encode(raw).decode()    # noqa: E731
        self._proof = {'Username': self.username, 'ClientEphemeral': text(mine),
                       'ClientProof': text(proof),
                       'SRPSession': info.get('SRPSession')}

    def submit(self, solved=None):
        head = {'x-pm-human-verification-token': solved,
                'x-pm-human-verification-token-type': 'captcha'} if solved else {}
        try:
            if self._proof is None:
                self._prove(head)
            got = self._ask('auth', self._proof, head)
        except ApiError as e:
            if e.code in (HUMAN_NEEDED, HUMAN_REFUSED):
                methods = e.details.get('HumanVerificationMethods') or []
                self.captcha = _captcha_page(e.details)
                # An answer that was not taken - it lasts minutes - is
                # refused with no new captcha beside it: one is given to the
                # proof sent without an answer (2026-12-26).
                if not self.captcha and solved:
                    return self.submit()
                if self.captcha and 'captcha' in methods:
                    return 'captcha'
                raise ApiError('Proton wants to check this sign-in in a way '
                               'SABI-VPN cannot show. Sign in once at '
                               'account.proton.me, then try again here.',
                               e.status, e.code)
            if e.code == WRONG_LOGIN:
                raise ApiError('Proton did not accept that username and '
                               'password.', e.status, e.code)
            raise
        try:
            proved = base64.b64decode(got.get('ServerProof') or '')
        except binascii.Error:
            proved = b''
        if not protonsrp.same(proved, self._expected):
            raise ApiError('What answered could not show it is Proton. '
                           'Nothing was signed in.')
        self._session = {'uid': got.get('UID'), 'access': got.get('AccessToken'),
                         'refresh': got.get('RefreshToken'),
                         'app': SIGN_IN_AS}
        if not all(self._session.values()):
            raise ApiError('Proton handed over no session.')
        # 1 is a code from an app, 2 a security key.
        wants = _seconds((got.get('2FA') or {}).get('Enabled'))
        if wants & 1:
            return 'code'
        if wants:
            self.drop()
            raise ApiError('This Proton account opens only with a security '
                           'key, which SABI-VPN cannot use. Add an authenticator '
                           'app to it at account.proton.me.')
        return 'done'

    def code(self, digits):
        try:
            self._ask('auth/2fa', {'TwoFactorCode': digits},
                      session=self._session)
        except ApiError as e:
            if e.code == WRONG_LOGIN and e.status != 401:
                raise ApiError('That code was not accepted. Type the one '
                               'showing now.', e.status, e.code)
            raise
        return 'done'

    def finish(self):
        """The session, kept. {'uid', 'email', 'tier', 'plan'}. One that
        turns out to be of no use here is ended instead."""
        try:
            session = dict(self._session, **_plan(self._session))
            try:
                user = _call('core/v4/users', session=session).get('User') or {}
            except ApiError:
                user = {}       # only a name to show; the session works without
            _keep_session(session)
        except Exception:
            self.drop()
            raise
        self._session = None
        return {'uid': session['uid'], 'tier': session['tier'],
                'plan': session['plan'],
                'email': str(user.get('Email') or user.get('Name')
                             or self.username)}

    def drop(self):
        """End the sign-in's own session; not worth waiting for or failing on."""
        session, self._session = self._session, None
        self._password = self._proof = None
        if session:
            threading.Thread(target=_end, args=(session,),
                             daemon=True).start()


def _end(session):
    try:
        _call('auth', 'DELETE', session=session, timeout=10)
    except ApiError:
        pass


def _plan(session):
    """The highest tier of server this account may open - 0 is free."""
    return _plan_in(_call('vpn/v2', session=session))


def _plan_in(got):
    vpn = got.get('VPN') or {}
    return {'tier': _seconds(vpn.get('MaxTier')),
            'plan': str(vpn.get('PlanTitle') or vpn.get('PlanName') or '')}


def _list_of(tier):
    return PAID if _seconds(tier) > 0 else FREE


def plan_of(uid=None):
    """What Proton last said an account is, the one in use unless named:
    {'tier': FREE or PAID, 'title': what to call it}. None when it is not
    known."""
    session = load_session(uid)
    if not session or session.get('tier') is None:
        return None
    tier = _list_of(session['tier'])
    return {'tier': tier, 'title': 'Free' if tier == FREE
            else str(session.get('plan') or 'Paid')}


def check_plan():
    """plan_of() the account in use, asked of Proton now."""
    with _LOCK:
        session = load_session()
        if not session:
            return None
        got, session = _signed('vpn/v2', session)
        _keep_session(dict(session, **_plan_in(got)))
        return plan_of()


# -- what is kept on disk ----------------------------------------------------

_LOCK = threading.RLock()


def _write_private(path, text):
    os.makedirs(os.path.dirname(path) or '.', exist_ok=True)
    tmp = f'{path}.{os.getpid()}.tmp'
    with open(tmp, 'w', encoding='utf-8', newline='') as f:
        f.write(text)
    windscribe._lock_down(tmp)
    os.replace(tmp, path)


def _write_json(path, value):
    try:
        os.makedirs(os.path.dirname(path) or '.', exist_ok=True)
        tmp = f'{path}.{os.getpid()}'
        with open(tmp, 'w', encoding='utf-8') as f:
            json.dump(value, f)
        os.replace(tmp, path)
    except OSError:
        pass


def _read_json(path):
    try:
        with open(path, encoding='utf-8') as f:
            got = json.load(f)
        return got if isinstance(got, dict) else {}
    except (OSError, ValueError):
        return {}


def _remove(path):
    try:
        os.remove(path)
        return True
    except OSError:
        return False


def _store():
    got = _read_json(ACCOUNT_FILE)
    if not isinstance(got.get('sessions'), dict):
        got['sessions'] = {}
    return got


def _keep_session(session):
    import accounts
    with _LOCK:
        store = _store()
        store['sessions'][session['uid']] = accounts._seal(json.dumps(session))
        _write_private(ACCOUNT_FILE, json.dumps(store))


def load_session(uid=None):
    """One account's session, the one in use unless named, or None."""
    import accounts
    store = _store()
    raw = accounts._open(store['sessions'].get(uid or store.get('active') or ''))
    try:
        got = json.loads(raw) if raw else None
    except ValueError:
        got = None
    return got if isinstance(got, dict) and got.get('refresh') else None


def have_credentials():
    return load_session() is not None


def state():
    """When the credential in AUTH_FILE ends, and whose it is. No secret."""
    return _read_json(STATE_PATH)


def forget():
    return [p for p in (AUTH_FILE, ACCOUNT_FILE, STATE_PATH) if _remove(p)]


def sign_out(uid):
    """Take one account's session away, here and at Proton - left alive it
    stays in the account's list of sessions. Proton not answering does not
    keep it here."""
    with _LOCK:
        session = load_session(uid)
        store = _store()
        store['sessions'].pop(uid, None)
        if store.get('active') == uid:
            store.pop('active')
            _remove(AUTH_FILE)
            _remove(STATE_PATH)
        _write_private(ACCOUNT_FILE, json.dumps(store))
    if session:
        threading.Thread(target=_end, args=(session,), daemon=True).start()


# -- the credential ----------------------------------------------------------


def _refreshed(session):
    """The session with new tokens, kept before they are used: Proton takes
    the old refresh token until then and not after."""
    try:
        got = _call('auth/refresh', 'POST', {
            'UID': session['uid'], 'ResponseType': 'token',
            'GrantType': 'refresh_token', 'RefreshToken': session['refresh'],
            'RedirectURI': 'https://protonvpn.com'},
            headers={'x-pm-uid': session['uid'],
                     'x-pm-appversion': session.get('app') or APP_VERSION})
    except ApiError as e:
        if e.code == SESSION_GONE:
            raise ApiError('Proton has ended this sign-in. Sign in to Proton '
                           'VPN again in Settings.', e.status, e.code)
        raise
    if not got.get('AccessToken') or not got.get('RefreshToken'):
        raise ApiError('Proton did not renew the sign-in.')
    session = dict(session, access=got['AccessToken'],
                   refresh=got['RefreshToken'])
    _keep_session(session)
    return session


def _signed(path, session, headers=None):
    """(answer, session): one request, and once more with new tokens when the
    access token has run out."""
    head = {'x-pm-max-tier': str(session.get('tier') or 0)}
    head.update(headers or {})
    try:
        return _call(path, session=session, headers=head), session
    except ApiError as e:
        if e.status != 401:
            raise
    session = _refreshed(session)
    return _call(path, session=session, headers=head), session


# Not before then: Proton said how long to wait.
_HOLD = {'until': 0.0}


def ensure_pass(force=False, margin=PASS_MARGIN):
    """A credential that is good for a while longer, in AUTH_FILE. Returns
    the state. Cheap when there is one: it only reads two small files."""
    with _LOCK:
        session = load_session()
        if not session:
            raise RuntimeError('no-proton-credentials')
        have = state()
        left = 0.0
        if have.get('uid') == session['uid'] and os.path.isfile(AUTH_FILE):
            left = float(have.get('exp') or 0) - time.time()
        if not force and left > margin:
            return have
        try:
            wait = _HOLD['until'] - time.time()
            if wait > 0:
                raise ApiError(f'Proton asked to wait {int(wait) + 1} s '
                               'before asking again.', 429)
            got, session = _signed(
                f'vpn/v1/browser/token?Duration={PASS_SECONDS}', session,
                {'x-pm-appversion': APP_VERSION})
        except ApiError as e:
            if e.retry_after:
                _HOLD['until'] = time.time() + e.retry_after
            # One that failed to be replaced early is still good.
            if not force and left > 30:
                return have
            raise
        if not got.get('Username') or not got.get('Password'):
            raise ApiError('Proton sent no credential for its servers.')
        _write_private(AUTH_FILE, f"{got['Username']}\n{got['Password']}\n")
        # From its length rather than the time inside it: that one is on
        # Proton's clock, and this one may be wrong.
        now = time.time()
        fresh = {'uid': session['uid'], 'at': int(now),
                 'exp': now + (_seconds(got.get('Expire')) or PASS_SECONDS)}
        _write_json(STATE_PATH, fresh)
        return fresh


def activate(uid):
    """Make this account the one in use, and buy its first credential."""
    with _LOCK:
        if not load_session(uid):
            raise ApiError('That Proton VPN account has no sign-in stored - '
                           'remove it and sign in again.')
        store = _store()
        store['active'] = uid
        _write_private(ACCOUNT_FILE, json.dumps(store))
        _remove(AUTH_FILE)
        return ensure_pass(force=True)


# -- the fleet ---------------------------------------------------------------


def _up(server):
    return (_seconds(server.get('Status')) > 0
            and not _seconds(server.get('ServicesDown')) & 3)


def pick(logicals, tier, per_city=PER_CITY, salt=''):
    """The exits worth writing out of Proton's list, for an account of this
    tier: {country, city, name, host, port, ip, exit}. A free account's are
    the free servers, a paid one's all the others.

    The list says nothing about load, so which few of a city's hundred are
    taken is decided by a hash salted with the account: the same ones every
    time for one person, and not the same ones for everybody. Different
    machines before a second exit of the same one.
    """
    from countries import NAMES
    entries, seen = [], set()
    for logical in logicals:
        needs = _seconds(logical.get('Tier'))
        if (needs > min(tier, MAX_TIER) or _list_of(needs) != _list_of(tier)
                or _seconds(logical.get('Features')) & LEFT_OUT):
            continue
        # Proton writes UK where the rest of the list this joins has GB.
        country = str(logical.get('ExitCountry') or '').lower()
        country = 'gb' if country == 'uk' else country
        if not re.fullmatch(r'[a-z]{2}', country):
            continue
        city = str(logical.get('City') or '') or NAMES.get(country) or country
        for server in logical.get('Servers') or []:
            host = str(server.get('Domain') or '').lower()
            label = str(server.get('Label') or '')
            port = paths.PROTON_PROXY_PORT + (int(label)
                                              if label.isdecimal() else 0)
            if (not host.endswith(paths.PROTON_PROXY_SUFFIX) or port > 65535
                    or not _up(server) or (host, port) in seen):
                continue
            seen.add((host, port))
            ip = str(server.get('EntryIP') or '')
            entries.append({
                'country': country, 'city': city, 'host': host, 'port': port,
                'name': str(logical.get('Name') or ''),
                'ip': ip if IS_IPV4.match(ip) else '',
                'exit': str(server.get('ExitIP') or ''),
                'order': hashlib.sha1(
                    f'{salt} {host} {port}'.encode()).digest()})

    codes = windscribe._city_codes({(e['country'], e['city'])
                                    for e in entries})
    by_city = {}
    for e in sorted(entries, key=lambda e: e['order']):
        by_city.setdefault((e['country'], e['city']), []).append(e)
    out = []
    for place, group in sorted(by_city.items()):
        nth = {}
        for e in group:
            e['again'] = nth[e['host']] = nth.get(e['host'], -1) + 1
        group.sort(key=lambda e: e['again'])         # stable: order within
        for e in group[:per_city or None]:
            e['code'] = codes[place]
            out.append(e)
    return out


def servers(per_city=PER_CITY):
    """What Proton lists for the account in use, ready to be written."""
    with _LOCK:
        session = load_session()
        if not session:
            raise ApiError('Sign in to Proton VPN first.')
        try:
            # Asked again each time: a plan bought since the sign-in opens
            # more of the list, and one that ended closes it.
            got, session = _signed('vpn/v2', session)
            session = dict(session, **_plan_in(got))
            _keep_session(session)
        except ApiError as e:
            if e.code == SESSION_GONE:
                raise
        got, session = _signed('vpn/v2/logicals', session)
    rows = got.get('LogicalServers')
    if not isinstance(rows, list):
        raise ApiError('Proton\'s server list was not in a shape this app '
                       'knows.')
    out = pick([r for r in rows if isinstance(r, dict)],
               _seconds(session.get('tier')), per_city, session['uid'])
    if not out:
        raise ApiError('Proton listed no servers this account can use.')
    return out


def resolve(host):
    """The address of a server the list gave none for, or None."""
    try:
        return socket.gethostbyname(host)
    except OSError:
        return None


def config_name(server):
    """The port is in the name because it is part of which exit this is: two
    exits of one machine have the same host and the same address."""
    return (f"{server['country']}-{server['code']}{MARK}{server['port']}."
            f"{server['host']}_{server['ip']}.ovpn")


def config_text(server):
    """A pinned config in the shape the pinning script writes, so that
    read_config finds the address on the remote line and the name the
    certificate must serve on the second comment line."""
    when = time.strftime('%Y-%m-%d %H:%M')
    return (f'# pinned from Proton VPN\'s server list on {when}\n'
            f"#   {server['host']} -> {server['ip']}\n"
            f"# Proton VPN exit {server['name']} - this app talks to the HTTPS "
            'proxy on the port below and never runs OpenVPN against it.\n'
            'client\n'
            'dev tun\n'
            'proto tcp\n'
            f"remote {server['ip']} {server['port']}\n")


def fleet_tier():
    """Which list the configs on disk came from. PAID when nothing was
    recorded: a paid account's was the only one ever fetched before this was
    kept, and a free account then fetches its own."""
    return FREE if _read_json(FLEET_PATH).get('tier') == FREE else PAID


def suits(uid=None):
    """Whether the servers on disk are from this account's own list. A free
    account is turned away by every server of the other one."""
    plan = plan_of(uid)
    return plan is None or plan['tier'] == fleet_tier()


def is_proton(name):
    return MARK in (name or '')


def write_configs(dest=None, per_city=PER_CITY):
    """Make the folder's Proton exits exactly the published list, already
    pinned. Every `.pv.` file is this module's own, so one Proton no longer
    lists - or that has moved - is taken away; nothing else is touched."""
    dest = dest or CONFIG_DIR
    fleet = servers(per_city)
    bare = sorted({s['host'] for s in fleet if not s['ip']})
    if bare:
        with concurrent.futures.ThreadPoolExecutor(max_workers=16) as ex:
            found = dict(zip(bare, ex.map(resolve, bare)))
        for s in fleet:
            s['ip'] = s['ip'] or found.get(s['host']) or ''
    wanted = {config_name(s): s for s in fleet if s['ip']}
    if not wanted:
        raise ApiError('None of Proton\'s server names could be resolved '
                       'from here. Connect SABI-VPN first, then try again.')
    os.makedirs(dest, exist_ok=True)
    try:
        already = [f for f in os.listdir(dest)
                   if f.endswith('.ovpn') and is_proton(f)]
    except OSError as e:
        raise ApiError(f'Could not read {dest}: {e}')

    # A timed copy ("01.8s-de-ber.pv....") is the same exit with a measured
    # time on the front, and is kept for as long as its exit is wanted.
    removed = sum(_remove(os.path.join(dest, name)) for name in already
                  if windscribe.STEM_HEAD.sub('', name) not in wanted)
    have = {windscribe.STEM_HEAD.sub('', n) for n in already}
    written, failed = 0, 0
    for name, server in wanted.items():
        if name in have:
            continue
        try:
            with open(os.path.join(dest, name), 'w', encoding='utf-8',
                      newline='\n') as f:
                f.write(config_text(server))
            written += 1
        except OSError:
            failed += 1
    _write_json(META_PATH, {
        windscribe.config_stem(name): {
            'city': s['city'], 'host': s['host'], 'name': s['name'],
            'exit': s['exit']} for name, s in wanted.items()})
    tier = (plan_of() or {}).get('tier') or PAID
    _write_json(FLEET_PATH, {'tier': tier})
    return {'folder': dest, 'total': len(wanted) - failed, 'tier': tier,
            'countries': len({s['country'] for s in wanted.values()}),
            'cities': len({(s['country'], s['city'])
                           for s in wanted.values()}),
            'written': written, 'removed': removed, 'failed': failed,
            'unresolved': len(fleet) - len(wanted)}


# -- keeping the credential fresh while it is in use -------------------------

_KEEPER = {'thread': None, 'used': 0.0}
# Set by the engine: whether a connection through these exits is up now.
IN_USE = None
# How long after the last use it goes on being renewed.
KEEP_FOR = 30 * 60


def touch():
    """Something is about to use the credential, or still is."""
    _KEEPER['used'] = time.time()
    with _LOCK:
        thread = _KEEPER['thread']
        if thread is None or not thread.is_alive():
            thread = _KEEPER['thread'] = threading.Thread(
                target=_keep, daemon=True, name='proton-pass')
            thread.start()


def _in_use():
    try:
        if IN_USE and IN_USE():
            _KEEPER['used'] = time.time()
    except Exception:
        pass
    return time.time() - _KEEPER['used'] < KEEP_FOR


def _keep():
    while _in_use():
        try:
            exp = float(ensure_pass().get('exp') or 0)
            wait = max(20.0, min(300.0, exp - time.time() - PASS_MARGIN + 5))
        except (ApiError, RuntimeError, OSError):
            wait = 45.0
        time.sleep(wait)
    with _LOCK:
        _KEEPER['thread'] = None
