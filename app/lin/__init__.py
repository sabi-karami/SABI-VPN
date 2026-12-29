"""SABI-VPN on Linux: the same page and the same engine, on GNOME's own parts.

Everything Windows-shaped in this app sits behind a handful of modules and
functions - the proxy setting, the window calls, the adapter, the sealed
passwords. This package has a Linux version of each and puts them in place
before anything else is imported, so the rest of the app is one copy for
both systems and does not know which it is on.

install() is called by main.py as soon as the paths are known, in the window
and in every process it starts. It imports nothing of GTK: a proxy worker has
no screen. install_api() is the window's half, called just before the Api is
made.
"""

import os
import sys
import types

HERE = os.path.dirname(os.path.abspath(__file__))
# What the package installs beside the app: pywebview, pystray and what they
# need, at the versions the Windows build uses.
VENDOR = os.path.join(os.path.dirname(os.path.dirname(HERE)), 'vendor')

# Set for this process's own window, and taken out again for anything else it
# opens (host.clean_env): a browser started with these would misbehave.
OURS = ('GDK_BACKEND', 'PYSTRAY_BACKEND', 'WEBKIT_DISABLE_DMABUF_RENDERER')


def _module(name, **names):
    made = types.ModuleType(name)
    made.__dict__.update(names)
    sys.modules[name] = made


def install():
    os.umask(0o077)
    if os.path.isdir(VENDOR) and VENDOR not in sys.path:
        sys.path.insert(0, VENDOR)

    # A window may not place itself, stay above the others or be told where
    # the screen is under Wayland; through XWayland it can do all three.
    os.environ.setdefault('GDK_BACKEND', 'x11')
    os.environ.setdefault('PYSTRAY_BACKEND', 'appindicator')
    if os.path.exists('/proc/driver/nvidia/version'):
        # WebKitGTK draws an empty window on NVIDIA's own driver without it.
        os.environ.setdefault('WEBKIT_DISABLE_DMABUF_RENDERER', '1')

    import paths
    paths.ICON = paths.ICON_PNG

    from lin import gproxy, gtkwin, instance
    sys.modules['winproxy'] = gproxy
    sys.modules['winwindow'] = gtkwin
    sys.modules['oneinstance'] = instance
    _module('vdesk', wanted=lambda: None, move=lambda *_: 'not on Linux')

    from lin import host, tunnel
    host.install()
    tunnel.install()


    if '--restore-proxy' in sys.argv:
        # At login, before SABI-VPN is opened: a machine that was switched off
        # while connected comes back pointed at a proxy that is not there.
        try:
            gproxy.SystemProxy(paths.SAVED_PROXY).restore()
        finally:
            raise SystemExit(0)


def install_api(Api, Tray, WidgetApi, webview):
    from lin import api
    api.install(Api, Tray, WidgetApi, webview)
