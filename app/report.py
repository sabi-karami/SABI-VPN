"""The report behind About's "Report a problem": what somebody fixing SABI-VPN
would ask for, with whatever says who this person is or where they go left
out.

Nothing here sends anything. The page shows the text in a box that can be
edited, and the button opens GitHub's own "new issue" page with it, in the
person's browser, signed in as themselves - so nothing leaves until they
press Submit there. The app could only post by itself with a token inside it,
and a token inside an app is everybody's.

An issue is public, so the settings are named one by one (SETTINGS) rather
than everything minus the secrets, and every line taken from a log goes
through scrub().
"""

import os
import re
import sys
import urllib.parse

import updates

NEW_ISSUE = updates.REPO + '/issues/new'
# What Windows will hand to a browser as one address. Past it the text goes
# by the clipboard and the page asks for it to be pasted.
URL_MAX = 1900
PASTE = ('The report is on your clipboard. Delete this line and press Ctrl+V '
         'here.')

PROVIDERS = {'prod': 'Surfshark', 'ws': 'Windscribe', 'nv': 'NordVPN',
             'fx': 'Firefox VPN', 'pv': 'Proton VPN'}
EXIT = re.compile(r'(?:\d+\.\d+s-)?\b([a-z]{2}-[a-z]{3})\.(prod|ws|nv|fx|pv)\.'
                  r'[^\s:\'"]+', re.I)

# The settings a report carries: each is a switch or a word out of a list.
# Nothing a person typed is here, and nothing gets here without being added.
SETTINGS = ('routeWith', 'systemProxy', 'killSwitch', 'webrtcGuard',
            'geoSpoof', 'proxyUse', 'relayOn', 'lanShare', 'source')

_SECRET_KEY = re.compile(r'pass|key|host|pin$|user|domain|token|secret|label',
                         re.I)


def system():
    """What SABI-VPN is running on: in a word, and with its version. On Linux
    lin/host.py answers instead."""
    try:
        ver = sys.getwindowsversion()
    except AttributeError:
        return sys.platform, sys.platform
    return 'Windows', f'Windows {ver.major}.{ver.minor}.{ver.build}'


def secrets_in(value, key=''):
    """Every string in the settings or the accounts that must never be in a
    report, wherever a log line may have repeated it."""
    if isinstance(value, dict):
        return {s for k, v in value.items() for s in secrets_in(v, str(k))}
    if isinstance(value, (list, tuple)):
        return {s for v in value for s in secrets_in(v, key)}
    if isinstance(value, str) and len(value) >= 4 and _SECRET_KEY.search(key):
        return {value}
    return set()


def scrub(text, secrets=()):
    """The text without addresses, sites, mail addresses, tokens, or the
    name this person's own account on the computer has."""
    text = str(text)
    for s in sorted(secrets, key=len, reverse=True):
        text = text.replace(s, '<private>')
    # An exit's name says its city and its provider, and the rest of it is
    # one address out of a public list.
    text = EXIT.sub(lambda m: f'{m.group(1).lower()} '
                              f'{PROVIDERS[m.group(2).lower()]}', text)
    text = re.sub(r'\b[a-z][a-z0-9+.-]*://\S+', '<url>', text, flags=re.I)
    text = re.sub(r'[\w.+-]+@[\w-]+(?:\.[\w-]+)+', '<email>', text)
    text = re.sub(r'\b[A-Z]:\\Users\\[^\\\s\'"]+', '<home>', text, flags=re.I)
    text = re.sub(r'(?<![\w/.])/home/[^/\s\'":]+', '<home>', text)
    # The target of a request, whatever it looks like: a machine on the
    # person's own network has a name with no dot in it.
    text = re.sub(r'\b(CONNECT|socks5) (?!<)\S+?(:\d+)(?=[\s:]|$)',
                  r'\1 <site>\2', text)
    text = re.sub(r'\b\d{1,3}(?:\.\d{1,3}){3}\b', '<ip>', text)
    text = re.sub(r'(?<![\w:])(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){7}'
                  r'|(?:[0-9a-f]{1,4}:)*[0-9a-f]{0,4}::[0-9a-f:]*)(?![\w:])',
                  '<ip>', text, flags=re.I)
    text = re.sub(r'\b(?:[a-z0-9_-]+\.)+[a-z][a-z0-9-]+\b',
                  lambda m: m.group(0) if re.fullmatch(
                      r'[\w-]+\.(?:py|exe|dll|log|json)', m.group(0), re.I)
                  else '<site>', text, flags=re.I)
    text = re.sub(r'\b(?=\w*\d)[A-Za-z0-9_+/=-]{24,}', '<token>', text)
    for me in {os.environ.get('USERNAME') or '', os.environ.get('USER') or ''}:
        if len(me) >= 3:
            text = re.sub(rf'\b{re.escape(me)}\b', '<me>', text, flags=re.I)
    return text


_STAMP = re.compile(r'^(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d)\s+(.*)$')


def _picked(text):
    """What was asked for: a place, or one server without its name when the
    name is not a provider's."""
    text = text.strip().strip('\'"')
    if text.startswith('file:'):
        m = EXIT.match(text[5:])
        return (f'{m.group(1).lower()} {PROVIDERS[m.group(2).lower()]}'
                if m else 'one server')
    return text if re.fullmatch(r'[a-z]{2}(/[\w -]{1,40})?|auto', text) else 'a place'


def connect_errors(text, secrets=(), most=6):
    """The last failures out of connect-errors.log: when, what was asked for,
    how it ended, and what the servers themselves said."""
    out = []
    for block in re.split(r'\n(?=\d{4}-\d\d-\d\d \d\d:\d\d:\d\d )', text):
        lines = [l for l in block.strip().split('\n') if l.strip()]
        m = _STAMP.match(lines[0]) if lines else None
        if not m or len(lines) < 2:
            continue
        # The traceback's last line is its error; the lines after that are
        # the exits' own (engine.failures_text).
        at = max((i for i, l in enumerate(lines)
                  if re.match(r'[A-Za-z_][\w.]*(?:Error|Exception)?(?::|$)', l)),
                 default=len(lines) - 1)
        said = []
        for l in lines[at + 1:at + 4]:
            why = re.sub(r'^\s*.*?\.ovpn: ', '', l)
            why = scrub(why, secrets).strip()
            if why not in said:
                said.append(why)
        out.append(f'{m.group(1)}  {_picked(m.group(2))}: '
                   + scrub(re.sub(r'^RuntimeError: ', '', lines[at]), secrets)
                   [:200] + ''.join(f'\n    {s[:200]}' for s in said))
    return out[-most:]


def log_summary(text, secrets=(), lines=600, most=12):
    """The end of proxy.log, the same thing said once with how often - which
    is what a failure looks like, without where anybody was going."""
    count, last = {}, {}
    for line in text.split('\n')[-lines:]:
        m = _STAMP.match(line)
        if not m:
            continue
        said, n = m.group(2), 1
        more = re.search(r' \((\d+) more like it\)$', said)
        if more:
            said, n = said[:more.start()], int(more.group(1))
        said = re.sub(r'\s+', ' ', scrub(said, secrets))[:180]
        count[said] = count.get(said, 0) + n
        last[said] = m.group(1)
    top = sorted(count, key=lambda s: last[s])[-most:]
    return [f'{last[s]}  {count[s]}x  {s}' for s in top]


def build(version, runs_on, settings, split=None, providers=(),
          connected=False, errors='', log='', secrets=()):
    """The whole text."""
    split = split or {}
    out = ['What happened, and what did you expect?', '', '', '',
           f'SABI-VPN {version}, {runs_on}',
           f'Connected now: {"yes" if connected else "no"}',
           f'Accounts: {", ".join(providers) or "none"}']
    for key in SETTINGS:
        v = settings.get(key)
        if isinstance(v, bool):
            v = 'on' if v else 'off'
        if v is not None and re.fullmatch(r'[\w-]{1,20}', str(v)):
            out.append(f'{key}: {v}')
    out.append(f'Split tunnel: {split.get("mode", "off")}, Iranian sites '
               f'{"on" if split.get("iran") else "off"}, '
               f'{len(split.get("apps") or [])} programs, '
               f'{len(split.get("domains") or [])} sites')
    errs = connect_errors(errors, secrets)
    out += ['', 'Last failed connects', '```'] + (errs or ['none']) + ['```']
    seen = log_summary(log, secrets)
    out += ['', 'End of the log', '```'] + (seen or ['empty']) + ['```']
    return '\n'.join(out)


def issue_url(title, text):
    """(address, whether the text has to be pasted). GitHub's form with the
    text in it, or, too long for an address, with a line saying where it is."""
    def at(body):
        return NEW_ISSUE + '?' + urllib.parse.urlencode(
            {'title': title, 'body': body})
    url = at(text)
    return (url, False) if len(url) <= URL_MAX else (at(PASTE), True)
