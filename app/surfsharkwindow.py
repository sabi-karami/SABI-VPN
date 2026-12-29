"""Surfshark's sign-in page, in a window that goes out through SABI-VPN.

The same arrangement as NordVPN's (app/nordwindow.py) and for the same
reasons - a process of its own, a throwaway profile, the browser's proxy
pointed at SABI-VPN's worker when SABI-VPN is connected - so this file is only what
differs.

It has to be their page. The login API turns programs away, and the form
carries a Cloudflare check that is drawn for Surfshark's own address and no
other, so neither can be had in a form of ours the way Windscribe's puzzle is.

Signing in is all there is to do. Once the page is past the login the window
asks it for a link hash, the same request Surfshark's own extension makes from
there, hands that back and closes. The email, password and two-factor code go
into the page and are not read.

If that request is ever refused, the page the person has landed on is the one
that approves a login code, with the code already in it: approving it finishes
the sign-in too (surfshark.check_login). A code lasts five minutes, which
typing a password and a two-factor code can outlast, so the app leaves a new
one's address in a file here and the window opens it - on that page only,
never while somebody may be typing.

The answer is in the result file:

  {'hash': text}        signed in, and this collects it
  {}                    the window was closed, or a code was approved
  {'unavailable': text} no window could be made
"""

import json
import os
import threading
import time
import urllib.parse

import nordwindow
import paths

FLAG = '--surfshark-window'

# The page that takes the code, in front of someone signed in.
CODE_PAGE = '/account/login-code'


# Asked of the page once it is past the login: starts the request the first
# time and says how it went after that. Once per page, so a refusal leaves the
# person on the page rather than asking over and over.
LINK = """(function(){
  if (!window.__relayLink) {
    window.__relayLink = {};
    fetch('/home/p_api/v1/account/authorization/link', {
      method: 'POST', credentials: 'same-origin',
      headers: {'content-type': 'application/json'}
    }).then(function(r){ return r.json(); }).then(function(d){
      window.__relayLink = {hash: (d && d.hash) || ''};
    }).catch(function(){});
  }
  return JSON.stringify(window.__relayLink);
})()"""

# Wide enough for the page's own two columns. At a phone-like 520 it squeezes
# them instead, and the form ends up below the bottom edge.
SIZE = (1060, 820)


def size_for(screen_height):
    """The window's size, on a screen this many (scaled) pixels high."""
    return SIZE[0], max(560, min(SIZE[1], screen_height - 90))


def screen_height():
    """gtkwin.screen_height on Linux."""
    import ctypes
    return ctypes.windll.user32.GetSystemMetrics(1)


def signed_in_at(address):
    """Whether an address is a page only somebody signed in is shown."""
    parts = urllib.parse.urlsplit(address or '')
    return (parts.scheme == 'https' and parts.hostname == 'my.surfshark.com'
            and parts.path.split('/')[1:2] in (['account'], ['home']))


def hash_in(answer):
    """The link hash out of what LINK said, or ''."""
    try:
        got = json.loads(answer or '{}')
    except (TypeError, ValueError):
        return ''
    found = got.get('hash') if isinstance(got, dict) else None
    return urllib.parse.unquote(found) if isinstance(found, str) else ''


def code_in(url):
    """The code an address carries, or ''."""
    query = urllib.parse.parse_qs(urllib.parse.urlsplit(url or '').query)
    return (query.get('code') or query.get('login-code') or [''])[0]


def should_reload(address, wanted, opened):
    """Whether the window is on the code page with a code that has run out.

    `wanted` is the address holding the newest code and `opened` the last one
    this window was sent to. Anywhere else - the login, the two-factor step -
    the person may be halfway through typing, and is left alone."""
    if not wanted or wanted == opened:
        return False
    parts = urllib.parse.urlsplit(address or '')
    return (parts.path.rstrip('/').endswith(CODE_PAGE)
            and code_in(address) != code_in(wanted))


def _next_file(out):
    return os.path.join(os.path.dirname(out), 'next.txt')


def run(argv):
    """Be the sign-in window rather than the app. argv is what follows FLAG:
    url, port, result file, profile folder."""
    url, port, out, profile = argv[0], int(argv[1] or 0), argv[2], argv[3]

    extra = nordwindow.proxy_argument(port)
    if extra:
        key = 'WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS'
        os.environ[key] = (os.environ.get(key, '') + ' ' + extra).strip()

    try:
        import ctypes
        ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID(
            'sabi.vpn.demo' if paths.DEMO else 'sabi.vpn')
    except Exception:
        pass

    try:
        width, height = size_for(screen_height())
    except Exception:
        width, height = size_for(768)

    try:
        import webview
        window = webview.create_window(
            'Sign in to Surfshark', url, width=width, height=height,
            resizable=True, background_color='#111113')
    except Exception as e:
        nordwindow._write(out, {'unavailable': str(e)})
        return

    answer = {}
    closed = threading.Event()
    window.events.closed += closed.set

    def watch():
        deadline = time.monotonic() + nordwindow.PATIENCE
        opened = url
        while not closed.is_set() and time.monotonic() < deadline:
            try:
                with open(_next_file(out), encoding='utf-8') as f:
                    wanted = f.read().strip()
            except OSError:
                wanted = ''
            try:
                address = window.get_current_url()
                if signed_in_at(address):
                    found = hash_in(window.evaluate_js(LINK))
                    if found:
                        answer['hash'] = found
                        break
                if should_reload(address, wanted, opened):
                    opened = wanted
                    window.load_url(wanted)
            except Exception:
                pass
            closed.wait(0.5)
        if not closed.is_set():
            window.destroy()

    try:
        webview.start(watch, gui='edgechromium', private_mode=True,
                      storage_path=profile,
                      icon=paths.ICON if os.path.isfile(paths.ICON) else None)
    except Exception as e:
        answer = {'unavailable': str(e)}
    nordwindow._write(out, answer)


class Window(nordwindow.Window):
    """One sign-in window, started and watched."""
    FLAG = FLAG
    PREFIX = 'relay-surfshark-'

    def is_open(self):
        return self.proc.poll() is None

    def renew(self, url):
        """The address with a new code in it, for the window to open when it
        is next on the page that takes one."""
        path = _next_file(self.out)
        try:
            with open(f'{path}.tmp', 'w', encoding='utf-8') as f:
                f.write(url)
            os.replace(f'{path}.tmp', path)
        except OSError:
            pass
