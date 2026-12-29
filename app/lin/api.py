"""The window's own methods that only make sense said the Linux way. Put onto
the Api and Tray classes before either is made, the way demo.install_api does.
"""

import os
import threading

import paths
from lin import gtkwin, host


def install(Api, Tray, WidgetApi, webview):
    gtkwin.prepare()

    def resetNetwork(self):
        if self._busy:
            return {'ok': False, 'error': 'Not while it is connecting. Try '
                                          'once it settles.'}
        if self._engine.running():
            try:
                self.disconnect()
            except Exception:
                pass
        try:
            ok, said = self._engine.tun.reset_network()
        except Exception as e:
            ok, said = False, str(e)[:200]
        if said == 'cancelled':
            return {'ok': False, 'cancelled': True,
                    'error': 'The password was not given, so nothing changed.'}
        self._holding = False
        self._retray('off')
        if ok:
            threading.Thread(target=self._look_up_self, daemon=True).start()
        return {'ok': ok, 'said': said, 'error': '' if ok else said,
                'lock': self._lock_state(), 'status': self.status()}

    def pickApps(self):
        """Programs for the split list, from the applications folder: an
        entry there names the program it starts."""
        import split
        folder = '/usr/share/applications'
        try:
            picked = self._window.create_file_dialog(
                webview.OPEN_DIALOG, allow_multiple=True,
                directory=folder if os.path.isdir(folder) else '/',
                file_types=('Applications (*.desktop)', 'All files (*.*)'))
        except Exception as e:
            return {'apps': [], 'error': f'Could not open the file picker: {e}'}
        names = []
        for path in picked or ():
            try:
                name = split.normalize_app(path)
            except split.Invalid:
                continue
            if name not in names:
                names.append(name)
        return {'apps': names}

    def runningApps(self):
        try:
            return {'apps': host.running_apps()}
        except OSError as e:
            return {'apps': [], 'error': str(e)[:200]}

    def clipboard():
        from gi.repository import Gdk, Gtk
        return Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD)

    def copy(self, text):
        def put():
            board = clipboard()
            board.set_text(str(text), -1)
            board.store()
        gtkwin.on_main(put)
        return {'ok': True}

    def paste(self):
        got = gtkwin.on_main(lambda: clipboard().wait_for_text())
        return (got or '').strip()[:4096]

    def showExport(self):
        path = getattr(self, '_last_export', None)
        if not path or not os.path.isfile(path):
            return {'ok': False, 'error': 'The file is not there any more.'}
        return shown(path)

    def shown(path):
        try:
            host.show_file(path)
        except OSError as e:
            return {'ok': False, 'error': str(e)}
        return {'ok': True}

    open_place = Api.openPlace

    def openPlace(self, which):
        if which != 'log':
            return open_place(self, which)
        path = os.path.join(paths.STATE_DIR, 'proxy.log')
        if not os.path.isfile(path):
            return {'ok': False, 'error': 'No log yet - it starts with the '
                                          'first connection.'}
        return shown(path)

    def startWindowDrag(self):
        gtkwin.start_drag(self._hwnd())

    Api.resetNetwork, Api.pickApps, Api.runningApps = (
        resetNetwork, pickApps, runningApps)
    Api.copy, Api.paste = copy, paste
    Api.showExport, Api.openPlace = showExport, openPlace
    Api.startWindowDrag = startWindowDrag

    def carry(self, x, y):
        """The widget, on its way with the pointer (lin/ui/carry.js)."""
        widget = self._api._widget
        if widget:
            gtkwin.carry(gtkwin.find(widget.title), x, y)

    WidgetApi.carry = carry

    start = Tray.start

    def start_tray(self):
        """On GTK's thread, and in GTK's own loop: run() would start a second
        loop on a thread of its own."""
        def go():
            import pystray
            pystray.Icon.run = pystray.Icon.run_detached
            return start(self)
        return bool(gtkwin.on_main(go, wait=15))

    Tray.start = start_tray

    show = Tray._show

    def show_window(self, *args):
        show(self, *args)
        gtkwin.come_forward(self.api._hwnd())

    Tray._show = show_window
