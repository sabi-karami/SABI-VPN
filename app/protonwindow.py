"""Proton's captcha, shown inside SABI-VPN's own window.

The captcha is a page of Proton's, and Proton lets no other page frame it
(`frame-ancestors`), so it cannot be an <iframe> in the sign-in sheet. Its own
apps show it in a browser control of theirs, and so does this: a second
browser with no frame, made a child of SABI-VPN's window and laid over the space
the sheet leaves for it. It moves with the window and has no title or taskbar
button of its own.

It is a second process, as NordVPN's window is (app/nordwindow.py), because
the way out is set per browser: this one goes through SABI-VPN when SABI-VPN is
connected, and the line does not open Proton's pages by itself.

A person solves it. LISTEN hears the one message that says so and takes the
token out of it; nothing here touches the puzzle.

The answer is in the result file:

  {'token': text}        solved
  {}                     closed first, or SABI-VPN's window went away
  {'unavailable': text}  no browser could be made
"""

import ctypes
import json
import os
import threading
import time

import nordwindow
import paths

FLAG = '--proton-window'

# Run over and over: the first time in each document it starts listening, and
# every time it answers with what has been heard, or null. The puzzle is in a
# frame from verify-api, which tells the page round it when it is solved.
LISTEN = """(function(){
  if (location.origin !== 'https://verify.proton.me') return null;
  if (!window.__relayHeard) {
    var heard = window.__relayHeard = {got: null};
    window.addEventListener('message', function(e){
      if (e.origin !== 'https://verify-api.proton.me') return;
      var d = e.data;
      if (d && d.type === 'pm_captcha' && typeof d.token === 'string')
        heard.got = d.token;
    });
  }
  return window.__relayHeard.got;
})()"""


def target(url, host, rect):
    """What run() is told, as the one argument it has for it."""
    left, top, wide, high = (int(round(float(v))) for v in rect)
    return json.dumps({'url': url, 'host': int(host or 0),
                       'rect': [left, top, max(wide, 1), max(high, 1)]})


def _settle(handle, host, rect):
    """Make one window the child of another, over `rect` of it."""
    user32 = ctypes.windll.user32
    user32.SetParent.argtypes = [ctypes.c_void_p, ctypes.c_void_p]
    user32.SetParent.restype = ctypes.c_void_p
    user32.GetWindowLongPtrW.argtypes = [ctypes.c_void_p, ctypes.c_int]
    user32.GetWindowLongPtrW.restype = ctypes.c_ssize_t
    user32.SetWindowLongPtrW.argtypes = [ctypes.c_void_p, ctypes.c_int,
                                         ctypes.c_ssize_t]
    user32.SetWindowPos.argtypes = [ctypes.c_void_p, ctypes.c_void_p] \
        + [ctypes.c_int] * 4 + [ctypes.c_uint]
    style, child, popup = -16, 0x40000000, 0x80000000
    now = user32.GetWindowLongPtrW(handle, style)
    user32.SetWindowLongPtrW(handle, style, (now & ~popup) | child)
    if not user32.SetParent(handle, host):
        user32.SetWindowLongPtrW(handle, style, now)
        return False
    # On top of the browser that draws SABI-VPN; SHOWWINDOW | FRAMECHANGED.
    user32.SetWindowPos(handle, None, *rect, 0x0040 | 0x0020)
    return True


def run(argv):
    """Be the captcha rather than the app. argv is what follows FLAG:
    target(), port, result file, profile folder."""
    told, port, out, profile = (json.loads(argv[0]), int(argv[1] or 0),
                                argv[2], argv[3])
    host, rect = told['host'], told['rect']

    extra = nordwindow.proxy_argument(port)
    if extra:
        key = 'WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS'
        os.environ[key] = (os.environ.get(key, '') + ' ' + extra).strip()

    try:
        import webview
        window = webview.create_window(
            'Prove you are a person', told['url'], width=420, height=560,
            # Off the screen until it is put in its place. Not hidden: a
            # hidden window never runs watch().
            **({'x': -20000, 'y': 0, 'frameless': True, 'focus': False}
               if host else {}),
            easy_drag=False, background_color='#ffffff')
    except Exception as e:
        nordwindow._write(out, {'unavailable': str(e)})
        return

    answer = {}
    closed = threading.Event()
    window.events.closed += closed.set

    def place():
        from System import Action
        window.events.shown.wait(20)    # there is no native window before it
        form = window.native
        handle = form.Handle.ToInt64()

        said = []
        form.Invoke(Action(lambda: said.append(_settle(handle, host, rect))))
        if not said[0]:
            raise OSError('SABI-VPN\'s window would not take it')

    def watch():
        if host:
            try:
                place()
            except Exception:
                window.move(120, 120)   # beside SABI-VPN, then, not inside it
        deadline = time.monotonic() + nordwindow.PATIENCE
        while not closed.is_set() and time.monotonic() < deadline:
            if host and not ctypes.windll.user32.IsWindow(ctypes.c_void_p(host)):
                break
            try:
                got = window.evaluate_js(LISTEN)
            except Exception:
                got = None              # between two documents
            if got:
                answer['token'] = str(got)
                break
            closed.wait(0.3)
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
    """One captcha, started and waited for."""
    FLAG = FLAG
    PREFIX = 'relay-proton-'
