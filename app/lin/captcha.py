"""protonwindow.py for GTK: Proton's captcha, shown inside SABI-VPN's own window.

On Windows it is a second process whose browser is made a child of SABI-VPN's
window, because a browser there takes its way out from its process's command
line. WebKitGTK takes it from the view, so here it is a second view in the
same window, laid over the space the sheet leaves for it. It is as far from
SABI-VPN's page as it was: a web process, cookies and a cache of its own, and
none of the calls the page can make.

A person solves it. protonwindow.LISTEN hears the one message that says so.
"""

import threading

import nordwindow
from lin import gtkwin
from protonwindow import LISTEN

EVERY = 300      # milliseconds between two looks


def target(url, host, rect):
    """What Window() is told: the page, SABI-VPN's window, and the place in it
    in the screen's own pixels."""
    return url, host, tuple(float(v) for v in rect)


def in_window(rect, scale):
    """That place in GTK's units, which are the page's own."""
    left, top, wide, high = (int(round(v / (scale or 1))) for v in rect)
    return max(left, 0), max(top, 0), max(wide, 1), max(high, 1)


class Window:
    """One captcha, put up and waited for. The answers are protonwindow's."""

    def __init__(self, told, port=None):
        self._answer, self._done, self._view = {}, threading.Event(), None
        url, host, rect = told
        if not (gtkwin.alive(host) and gtkwin.on_main(
                lambda: self._open(url, host, rect, port), wait=15)):
            raise OSError("SABI-VPN's window would not take it")

    def _open(self, url, host, rect, port):
        from gi.repository import GLib, Gtk
        layers = host.window.get_child()
        if not isinstance(layers, Gtk.Overlay):
            return False
        view = self._view = gtkwin.separate_view(port)
        left, top, wide, high = in_window(rect, host.window.get_scale_factor())
        view.set_halign(Gtk.Align.START)
        view.set_valign(Gtk.Align.START)
        view.set_margin_start(left)
        view.set_margin_top(top)
        view.set_size_request(wide, high)
        view.connect('web-process-terminated', lambda *_: self._end(
            {'unavailable': 'the page stopped'}))
        view.connect('destroy', lambda *_: self._done.set())
        layers.add_overlay(view)
        view.show()
        view.grab_focus()
        view.load_uri(url)
        GLib.timeout_add(EVERY, self._look)
        return True

    def _look(self):
        if self._done.is_set() or self._view is None:
            return False
        self._view.evaluate_javascript(LISTEN, -1, None, None, None, self._heard)
        return True

    def _heard(self, view, task):
        try:
            got = view.evaluate_javascript_finish(task)
        except Exception:
            return              # between two documents
        if got and got.is_string() and got.to_string():
            self._end({'token': got.to_string()})

    def _end(self, answer):
        if not self._done.is_set():
            self._answer = answer
            self._done.set()

    def wait(self):
        """Blocks until it is solved, closed, or has stood long enough."""
        self._done.wait(nordwindow.PATIENCE)
        self.close()
        return self._answer

    def close(self):
        self._done.set()

        def go():
            view, self._view = self._view, None
            if view is not None:
                view.destroy()
        gtkwin.on_main(go)
