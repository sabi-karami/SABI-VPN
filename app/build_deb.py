"""Build SABI-VPN's .deb for Ubuntu 24.04 and newer, on any system.

    python app/build_deb.py [--cache FOLDER]

Nothing of Debian's is needed: a .deb is an ar archive of two tarballs, and
both are written here, with the modes and owners they have to have. What is
not in the repository - sing-box, and the few Python packages Ubuntu does not
carry - is downloaded once, checked against the digests below, and kept in
build/deb-cache. The relay's client is built from mobile/core with Go.

The page and the engine go in as they are, but for line endings and the
sentences that name Windows (lin/wording.py). app/lin is the Linux side.
"""

import hashlib
import io
import json
import os
import re
import subprocess
import sys
import tarfile
import tempfile
import time
import urllib.request
import zipfile

import build
from lin import wording

HERE, ROOT = build.HERE, build.ROOT
PKG = os.path.join(HERE, 'lin', 'pkg')
LIB = 'usr/lib/sabi-vpn'

SING_BOX = '1.14.4'
SING_BOX_DIR = f'sing-box-{SING_BOX}-linux-amd64'
FILES = {
    f'{SING_BOX_DIR}.tar.gz':
        '699a1b510aa4396b2176d32d1181920399ebf1e267835da6f3b598d0f7c24968',
    'bottle-0.13.5-py2.py3-none-any.whl':
        '34b4b21ca35a387d7870a5d05550620eb4eedc19210b8746040f809358f7ffa8',
    'proxy_tools-0.1.0.tar.gz':
        'ccb3751f529c047e2d8a58440d86b205303cf0fe8146f784d1cbcd94f0a28010',
    'pystray-0.19.5-py2.py3-none-any.whl':
        'a0c2229d02cf87207297c22d86ffc57c86c227517b038c0d3c59df79295ac617',
    'pywebview-6.2.1-py3-none-any.whl':
        '9d07275f53894ab4d5e2e0e996227193e7187dec276d9b624dccbce029216b46',
    'six-1.17.0-py2.py3-none-any.whl':
        '4721f391ed90541fddacab5acf947aa0d3dc7d27b2e1e8eda2be8970586c3274',
    'typing_extensions-4.16.0-py3-none-any.whl':
        '481caa481374e813c1b176ada14e97f1f67a4539ce9cfeb3f350d78d6370c2e8',
}

# Windows' own, with stand-ins in app/lin, and what only builds or tests.
LEFT_OUT = {'build.py', 'build_deb.py', 'make_icon.py', 'winproxy.py',
            'winwindow.py', 'vdesk.py', 'oneinstance.py', 'hold-exercise.py'}
TEXT = ('.py', '.sh', '.js', '.css', '.html', '.json', '.txt', '.svg', '.ovpn',
        '.xml', '.policy', '.desktop')


def fetch(name, cache):
    """The file from the cache or the network, only ever with its digest."""
    path = os.path.join(cache, name)
    if not os.path.isfile(path):
        if name.startswith('sing-box'):
            url = ('https://github.com/SagerNet/sing-box/releases/download/'
                   f'v{SING_BOX}/{name}')
        else:
            project, version = re.match(
                r'([A-Za-z_]+)-([\d.]+?)(?:-py|\.tar)', name).groups()
            with urllib.request.urlopen(
                    f'https://pypi.org/pypi/{project}/{version}/json',
                    timeout=60) as r:
                url = next(u['url'] for u in json.load(r)['urls']
                           if u['filename'] == name)
        print('fetching', name)
        with urllib.request.urlopen(url, timeout=300) as r:
            data = r.read()
        os.makedirs(cache, exist_ok=True)
        with open(path, 'wb') as f:
            f.write(data)
    with open(path, 'rb') as f:
        data = f.read()
    if hashlib.sha256(data).hexdigest() != FILES[name]:
        raise RuntimeError(f'{path} is not the file this build expects')
    return data


def lf(data):
    return data.replace(b'\r\n', b'\n')


class Tree:
    """What goes in the package: path -> (bytes, mode)."""

    def __init__(self):
        self.files = {}

    def add(self, path, data, mode=0o644):
        if isinstance(data, str):
            data = data.encode('utf-8')
        self.files[path] = (data, mode)

    def copy(self, path, source, mode=0o644):
        with open(source, 'rb') as f:
            data = f.read()
        self.add(path, lf(data) if source.endswith(TEXT) or '.' not in
                 os.path.basename(source) else data, mode)

    def copy_dir(self, path, source, skip=lambda rel: False):
        for folder, dirs, files in os.walk(source):
            dirs[:] = [d for d in dirs if d != '__pycache__']
            for name in files:
                full = os.path.join(folder, name)
                rel = os.path.relpath(full, source).replace(os.sep, '/')
                if not skip(rel):
                    self.copy(f'{path}/{rel}', full)


# This package of that version: raised when only the package changes, so that
# apt sees an upgrade.
REVISION = 1


def newest_version():
    """The desktop version the notes in this tree are for, unless the release
    says otherwise."""
    if os.environ.get('RELAY_VERSION'):
        return build.version_string()
    with open(os.path.join(ROOT, 'whatsnew.json'), encoding='utf-8') as f:
        return next(e['version'] for e in json.load(f)
                    if e.get('platform') == 'desktop')


def read(*parts):
    with open(os.path.join(*parts), encoding='utf-8', newline='') as f:
        return f.read().replace('\r\n', '\n')


def add_app(tree, version):
    app = f'{LIB}/app'
    for name in sorted(os.listdir(HERE)):
        if (name.endswith('.py') and name not in LEFT_OUT
                and not name.endswith('-test.py')):
            tree.add(f'{app}/{name}', wording.swap(
                read(HERE, name), wording.PYTHON.get(name, []), name))
    tree.copy_dir(f'{app}/lin', os.path.join(HERE, 'lin'),
                  lambda rel: rel.startswith(('pkg/', 'ui/'))
                  or rel in ('wording.py', 'root_helper.py'))
    tree.copy_dir(f'{app}/ui', os.path.join(HERE, 'ui'),
                  lambda rel: rel == 'index.html' or rel in wording.FRAMES
                  or rel.endswith('-test.html'))
    tree.copy_dir(f'{app}/ui', os.path.join(HERE, 'lin', 'ui'))
    tree.add(f'{app}/ui/index.html', wording.page(read(HERE, 'ui', 'index.html')))
    for name, table in wording.FRAMES.items():
        tree.add(f'{app}/ui/{name}', wording.swap(
            read(HERE, 'ui', name),
            table + (wording.APP_JS if name == 'app.js' else []), name))
    tree.copy(f'{app}/assets/app.png', os.path.join(HERE, 'assets', 'app.png'))
    tree.copy_dir(f'{app}/lists', os.path.join(ROOT, 'lists'),
                  lambda rel: rel.endswith('.py'))
    tree.add(f'{app}/whatsnew.json', json.dumps(
        wording.news(json.loads(read(ROOT, 'whatsnew.json'))), indent=1))
    tree.add(f'{app}/version.txt', version + '\n')
    tree.add(f'{app}/packaged.flag', 'Installed from the .deb (app/paths.py).\n')

    # The first-run servers, without credentials, and the provider's own
    # public files - only what is in git, as a public Windows build does.
    with tempfile.TemporaryDirectory() as tmp:
        for path in build.write_public_starters(tmp):
            if not build._safe_public_server(path):
                raise RuntimeError(f'{path} carries a credential')
            tree.copy(f'{app}/servers/{os.path.basename(path)}', path)
    for path in build.public_configs():
        if not build._safe_public_server(path):
            raise RuntimeError(f'{path} carries a credential')
        tree.copy(f'{app}/configs/{os.path.basename(path)}', path)

    tree.copy(f'{LIB}/core/ovpn-proxy.py', os.path.join(ROOT, 'core', 'ovpn-proxy.py'))
    for name in ('resolve-ovpn-remote.sh', 'ovpn-lib.sh'):
        tree.copy(f'{LIB}/linux/{name}', os.path.join(ROOT, 'linux', name), 0o755)
    tree.copy(f'{LIB}/sabi-vpn-root', os.path.join(HERE, 'lin', 'root_helper.py'), 0o755)


def add_vendor(tree, cache):
    vendor = f'{LIB}/vendor'
    # webview/js/lib stays: without the polyfill in it, pywebview puts its own
    # scripts in whatever order the disk lists them, and on some machines the
    # window came up empty.
    skip = re.compile(r'^webview/lib/|(^|/)(__pyinstaller|examples)/|_win32|_darwin|'
                      r'platforms/(android|cef|cocoa|edgechromium|mshtml|qt|'
                      r'win32|winforms)|\.(dll|jar|exe)$')
    for name in FILES:
        if name.endswith('.whl'):
            with zipfile.ZipFile(io.BytesIO(fetch(name, cache))) as z:
                for item in z.namelist():
                    if not item.endswith('/') and not skip.search(item):
                        tree.add(f'{vendor}/{item}', z.read(item))
            if name.startswith('pywebview') and \
                    f'{vendor}/webview/js/lib/polyfill.js' not in tree.files:
                raise RuntimeError('pywebview without its polyfill opens an '
                                   'empty window')
        elif name.startswith('proxy_tools'):
            with tarfile.open(fileobj=io.BytesIO(fetch(name, cache))) as t:
                for item in t.getmembers():
                    m = re.fullmatch(r'[^/]+/(proxy_tools/\w+\.py)', item.name)
                    if m:
                        tree.add(f'{vendor}/{m.group(1)}', t.extractfile(item).read())
        else:
            with tarfile.open(fileobj=io.BytesIO(fetch(name, cache))) as t:
                box = t.extractfile(f'{SING_BOX_DIR}/sing-box').read()
                tree.add(f'{LIB}/sing-box', box, 0o755)
                tree.add('usr/share/doc/sabi-vpn/sing-box-LICENSE.txt',
                         t.extractfile(f'{SING_BOX_DIR}/LICENSE').read())


def add_client(tree):
    with tempfile.TemporaryDirectory() as tmp:
        out = os.path.join(tmp, 'relay-tunnel')
        subprocess.run(
            ['go', 'build', '-trimpath', '-ldflags', '-s -w', '-o', out,
             './cmd/relay-tunnel'],
            cwd=os.path.join(ROOT, 'mobile', 'core'), check=True,
            env=dict(os.environ, GOOS='linux', GOARCH='amd64', CGO_ENABLED='0'))
        with open(out, 'rb') as f:
            tree.add(f'{LIB}/relay-tunnel', f.read(), 0o755)


def add_desktop(tree):
    from PIL import Image
    tree.copy('usr/bin/sabi-vpn', os.path.join(PKG, 'sabi-vpn'), 0o755)
    tree.copy('usr/share/applications/sabi-vpn.desktop',
              os.path.join(PKG, 'sabi-vpn.desktop'))
    tree.copy('etc/xdg/autostart/sabi-vpn-restore.desktop',
              os.path.join(PKG, 'sabi-vpn-restore.desktop'))
    tree.copy('usr/share/polkit-1/actions/org.sabi.vpn.policy',
              os.path.join(PKG, 'org.sabi.vpn.policy'))
    tree.copy('usr/share/doc/sabi-vpn/copyright', os.path.join(ROOT, 'LICENSE'))
    icon = Image.open(os.path.join(HERE, 'assets', 'app.png')).convert('RGBA')
    for size in (48, 64, 128, 256):
        out = io.BytesIO()
        icon.resize((size, size), Image.LANCZOS).save(out, 'PNG')
        tree.add(f'usr/share/icons/hicolor/{size}x{size}/apps/sabi-vpn.png',
                 out.getvalue())


def tarball(files, when, mode):
    """root's, in order, with every folder on the way."""
    out = io.BytesIO()
    with tarfile.open(fileobj=out, mode=mode, format=tarfile.GNU_FORMAT) as tar:
        def put(name, data=None, bits=0o755):
            info = tarfile.TarInfo('./' + name if name else './')
            info.mtime, info.mode = when, bits
            info.uname = info.gname = 'root'
            info.type = tarfile.DIRTYPE if data is None else tarfile.REGTYPE
            info.size = len(data or b'')
            tar.addfile(info, io.BytesIO(data) if data is not None else None)
        made = {''}
        put('')
        for path in sorted(files):
            parts = path.split('/')[:-1]
            for i in range(1, len(parts) + 1):
                folder = '/'.join(parts[:i])
                if folder not in made:
                    made.add(folder)
                    put(folder)
            put(path, *files[path])
    return out.getvalue()


def ar(members, when):
    out = b'!<arch>\n'
    for name, data in members:
        out += (f'{name:<16}{when:<12}{0:<6}{0:<6}{"100644":<8}'
                f'{len(data):<10}`\n').encode('ascii')
        out += data + (b'\n' if len(data) % 2 else b'')
    return out


def main():
    cache = (sys.argv[sys.argv.index('--cache') + 1] if '--cache' in sys.argv
             else os.path.join(ROOT, 'build', 'deb-cache'))
    version = newest_version()
    package = f'{version}-{REVISION}'
    when = int(os.environ.get('SOURCE_DATE_EPOCH') or time.time())

    tree = Tree()
    add_app(tree, version)
    add_vendor(tree, cache)
    add_client(tree)
    add_desktop(tree)
    for path, (data, _) in tree.files.items():
        if path.endswith('.py'):
            compile(data, path, 'exec')

    size = sum(len(d) for d, _ in tree.files.values()) // 1024
    control = {'control': (read(PKG, 'control').replace('@VERSION@', package)
                           .replace('@SIZE@', str(size)).encode(), 0o644),
               'triggers': (read(PKG, 'triggers').encode(), 0o644),
               'conffiles': (b'/etc/xdg/autostart/sabi-vpn-restore.desktop\n', 0o644),
               'md5sums': (''.join(
                   f'{hashlib.md5(d).hexdigest()}  {p}\n'
                   for p, (d, _) in sorted(tree.files.items())).encode(), 0o644),
               'postinst': (read(PKG, 'postinst').encode(), 0o755),
               'prerm': (read(PKG, 'prerm').encode(), 0o755)}
    out = os.path.join(ROOT, 'dist', f'sabi-vpn_{package}_amd64.deb')
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with open(out, 'wb') as f:
        f.write(ar([('debian-binary', b'2.0\n'),
                    ('control.tar.xz', tarball(control, when, 'w:xz')),
                    ('data.tar.xz', tarball(tree.files, when, 'w:xz'))], when))
    print(f'{out}  {os.path.getsize(out) / 1e6:.1f} MB, '
          f'{len(tree.files)} files, version {package}')


if __name__ == '__main__':
    main()
