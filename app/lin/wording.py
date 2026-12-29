"""What the app says about Windows, said about Linux.

Applied by build_deb.py to the packaged copies only. Each entry is exact text
from the source, and the build stops on one that is not there any more: a
sentence reworded upstream is then a line to fix here rather than a window
that talks about UAC on Ubuntu. FRAMES is the same thing for the drawing: the
lines that lin/ui/soft.js needs changed.
"""

INDEX = [
    ('route Windows, proxy or tunnel, split tunnel',
     'route this PC, proxy or tunnel, split tunnel'),
    ("Removes SABI-VPN's firewall filters and rules and lets\n"
     '          every program out again. Windows asks for administrator rights.',
     "Removes SABI-VPN's firewall block and routes and lets\n"
     '          every program out again. Asks for your password.'),
    ('For when an antivirus and the kill switch leave\n          this PC offline.',
     'For when the kill switch leaves\n          this PC offline.'),
    ('how Windows is sent through SABI-VPN', 'how this PC is sent through SABI-VPN'),
    ('How Windows is routed', 'How this PC is routed'),
    ('The kill switch keeps Windows\n'
     '        pointed at SABI-VPN when a connection drops, so pages fail instead of\n'
     '        leaving on your own address. In Tunnel mode, if sing-box itself goes,\n'
     '        Windows Firewall blocks everything but SABI-VPN until it reconnects. The\n'
     '        lock does the same whenever SABI-VPN is not connected at all: from\n'
     '        Windows starting, after Disconnect, after quitting. Turning it on or\n'
     '        off asks for administrator approval once. Sign-in and Update servers\n'
     '        need a connection while it is on.',
     'The kill switch keeps this PC\n'
     '        pointed at SABI-VPN when a connection drops, so pages fail instead of\n'
     '        leaving on your own address. In Tunnel mode, if sing-box itself goes,\n'
     '        the firewall blocks everything but SABI-VPN until it reconnects or you\n'
     '        press Disconnect.'),
    ('The proxy serves here whether\n        Windows is routed',
     'The proxy serves here whether\n        this PC is routed'),
    ('<b>System</b> is whatever Windows is set to',
     '<b>System</b> is whatever Ubuntu is set to'),
    ('Whatever Windows is set to go out by',
     'Whatever Ubuntu is set to go out by'),
    ('Turning this on shows a\n'
     '        Windows permission prompt, once, to open the firewall for it. Turning it\n'
     '        off may ask again.',
     "If Ubuntu's firewall (ufw) is on, turning this on\n"
     '        asks for your password, once, to open the port. Turning it off\n'
     '        may ask again.'),
    ('Allow in Windows Firewall', 'Allow in the firewall'),
    ('each on a port of its own. Windows\n      is not pointed',
     'each on a port of its own. This PC\n      is not pointed'),
    ("sealed with your Windows account's key", 'sealed with a key of your own account'),
]

APP_JS = [
    ('Pointing Windows at it', 'Pointing this PC at it'),
    ('Windows was left alone, so point', 'This PC was left alone, so point'),
    ('`Windows security blocked ${', '`This PC would not run ${'),
    (" from running, `\n      + 'so the relay could not start.",
     ", `\n      + 'so the relay could not start."),
    ("Your server is not the problem. Allow '\n"
     "      + 'it in Windows Security → Protection history, or turn the relay off '",
     "Your server is not the problem. Install '\n"
     "      + 'the SABI-VPN package again, or turn the relay off '"),
    ('`Windows is back to normal.', '`Your network is back to normal.'),
    ('and Windows Firewall is holding everything but SABI-VPN',
     'and the firewall is holding everything but SABI-VPN'),
    ('and Windows went back to your own line', 'and this PC went back to your own line'),
    ('Putting Windows back', 'Putting your network back'),
    ('Windows is not sent through SABI-VPN right now',
     'This PC is not sent through SABI-VPN right now'),
    ('ignore the Windows proxy.', 'ignore the proxy setting.'),
    ('SABI-VPN sets the Windows proxy.', 'SABI-VPN sets the system proxy.'),
    ('Tunnel needs sing-box.exe beside SABI-VPN, and this copy does not have it.',
     'Tunnel needs the installed SABI-VPN package, and part of it is missing.'),
    ('Windows will ask for administrator approval each time this connects.',
     'Ubuntu will ask for your password when this connects.'),
    ('Windows would not take that.', 'Ubuntu would not take that.'),
    ('Windows named nothing running', 'There is nothing running'),
    ('Windows would not say what is running.', 'Could not read what is running.'),
    ('Windows may ask for approval.', 'Ubuntu may ask for your password.'),
    ('Windows lets other devices in.', 'Nothing here is blocking other devices.'),
    ('`Windows lets other devices in, but not from', '`Other devices get in, but not from'),
    ('Windows is blocking other devices: the firewall rule for this port is missing.',
     'The firewall may be blocking other devices: SABI-VPN has not opened this port.'),
    ('Windows treats this Wi-Fi as Public and blocks other devices. Set it to '
     'Private in Windows settings.', 'This network blocks other devices.'),
    ('Could not check the Windows firewall.', 'Could not check the firewall.'),
    ('Waiting for Windows to ask permission…', 'Waiting for permission…'),
    ('Windows is now pointed at', 'This PC is now pointed at'),
    ("`Through Windows' proxy, ", '`Through the system proxy, '),
    ('Windows has no proxy set, so the lookups', 'Ubuntu has no proxy set, so the lookups'),
    ("looked up through Windows' proxy, ", 'looked up through the system proxy, '),
    ('Windows has no proxy set, so names', 'Ubuntu has no proxy set, so names'),
    ('Windows proxy settings have been put back.', 'Your proxy settings have been put back.'),
    ('While connected, Windows takes the exit’s time zone and',
     'While connected, this PC takes the exit’s time zone (Ubuntu asks for '
     'your password to change it) and'),
    ('Windows will ask for administrator rights…', 'Waiting for your password…'),
    ('gost.exe is missing', 'relay-tunnel is missing'),
    # gproxy.chrome_follows: said only where Chrome would go out directly.
    ("? 'Everything on this PC now goes through this connection.'",
     "? (window.relayChromeAside && !status.tun\n"
     "              ? 'Programs that use the system proxy now go through this '\n"
     "                + 'connection. On this desktop Chrome, Edge and Chromium do '\n"
     "                + 'not: for those, choose Tunnel in Settings, Routing.'\n"
     "              : 'Everything on this PC now goes through this connection.')"),
    ("+ 'a program that ignores it still goes out directly.';",
     "+ (window.relayChromeAside\n"
     "          ? 'on this desktop Chrome, Edge and Chromium do not, and go out '\n"
     "            + 'directly. Use Tunnel for them.'\n"
     "          : 'a program that ignores it still goes out directly.');"),
]

FRAMES = {
    'app.js': [
        ('this.frame = requestAnimationFrame(tick);',
         'this.frame = relayFrames.next(tick);'),
        ('cancelAnimationFrame(this.frame);', 'relayFrames.drop(this.frame);'),
    ],
    'sphere.js': [
        ('requestAnimationFrame(frame);', 'relayFrames.next(frame);'),
        ('antialias: true,', 'antialias: !window.relaySoft,'),
        ('icosphere(5)', 'icosphere(window.relaySoft ? 4 : 5)'),
        # Drawn half as large again and scaled down, in place of the above.
        ('const dpr = Math.min(devicePixelRatio || 1, 2);',
         'const dpr = window.relaySoft ? 1.5 : Math.min(devicePixelRatio || 1, 2);'),
    ],
    'netring.js': [
        ('raf = requestAnimationFrame(frame);', 'raf = relayFrames.next(frame);'),
        ('Math.min(0.05, (now - last) / 1000)',
         'Math.min(window.relaySoft ? 0.25 : 0.05, (now - last) / 1000)'),
    ],
    'widget.html': [
        ('</style>', '</style>\n<link rel="stylesheet" href="card.css">'),
        ('<script src="mercury.js"></script>',
         '<script src="mercury.js"></script>\n<script src="carry.js"></script>'),
        ('if (far) window.pywebview.api.moved();', 'if (far) relayCarry.drop();'),
    ],
    'overlay.html': [
        ('</style>', '</style>\n<link rel="stylesheet" href="card.css">'),
        ('{ .live { animation: none; } }',
         '{ .live { animation: none; } }\n'
         '  html[data-soft] .live { animation: none; }'),
        ('* 0.25;', '* (window.relaySoft ? 1 : 0.25);'),
    ],
}

PYTHON = {
    'main.py': [
        ('(relay-tunnel.exe)', '(relay-tunnel)'),
        ("use the Windows proxy stay '", "use the system proxy stay '"),
        ("Windows was not given '\n                'administrator approval, or did not finish.",
         "the password was not '\n                'given, or it did not finish."),
        ("'by the Windows proxy setting'", "'by the system proxy setting'"),
        ("f'Windows security blocked ", "f'This PC would not run "),
    ],
    'tunnel.py': [
        ('Windows error 10053', 'connection aborted'),
        ('Windows error 10013', 'permission denied'),
        ('Windows security blocked ', 'This PC would not run '),
    ],
    'pin.py': [
        ('Windows is set to the proxy {where}', 'Ubuntu is set to the proxy {where}'),
        ("Windows\\' proxy {where} asks", 'The system proxy {where} asks'),
        ("Windows\\' proxy {where} will", 'The system proxy {where} will'),
    ],
    'phoneexport.py': [
        ('Windows keeps that name for itself', 'Windows does not allow that name'),
    ],
    'updates.py': [
        ('GitHub did not list a Windows release', 'GitHub did not list a Linux release'),
    ],
}


# What's new, less what only happened on Windows: how a line there starts.
NOT_NEWS = (
    "SABI-VPN opens again after unzipping it",
    'Windows error 87 ',
    'Updating from About ',
    'Copies before this one cannot update themselves',
)


def news(entries):
    """whatsnew.json's entries without those lines, and without the versions
    that had nothing else."""
    out = [{**e, 'items': [i for i in e['items'] if not i.startswith(NOT_NEWS)]}
           for e in entries]
    return [e for e in out if e['items']]


def swap(text, table, name):
    for old, new in table:
        if old not in text:
            raise RuntimeError(f'{name} no longer says {old!r}: '
                               f'fix app/lin/wording.py')
        text = text.replace(old, new)
    return text


def page(html):
    """index.html, with this package's own stylesheet and script in it."""
    html = swap(html, INDEX, 'index.html')
    return swap(html, [
        ('</head>', '<link rel="stylesheet" href="linux.css">\n</head>'),
        ('<script src="sphere.js"></script>',
         '<script src="soft.js"></script>\n<script src="sphere.js"></script>'),
        ('<script src="app.js"></script>',
         '<script src="app.js"></script>\n<script src="linux.js"></script>\n'
         '<script src="clicks.js"></script>'),
    ], 'index.html')
