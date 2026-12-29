"""The release page's text for one release, from whatsnew.json.

    python .github/release-notes.py v0.5.0

Which file is for which device, then what is new in each app. The same list
is what the apps show once after an update. An app with no entry for that
exact version is left out; with none at all this fails, and so does the
release.
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APPS = (('desktop', 'Windows and Linux'), ('android', 'Android and Android TV'))

FILES = '''\
| Your device | File |
| --- | --- |
| Windows 10 or 11, 64-bit | `SABI-VPN-windows-x64-v{v}.zip` |
| Android phone, tablet or TV, Android 7 or newer | `sabi-vpn-android-v{v}.apk` |
| Ubuntu 24.04 or newer, 64-bit | `sabi-vpn_{v}-1_amd64.deb` |

**Windows:** extract the whole ZIP, then run `SABI-VPN.exe`. It is not code-signed, so Windows may warn about an unknown app: press **More info**, then **Run anyway**.

**Android:** open the file on the phone and allow the install.

**Ubuntu:** in the folder it was downloaded to, run `sudo apt install ./sabi-vpn_{v}-1_amd64.deb`

Accounts are not included: you sign in with your own. The `.sha256` files are for checking a download, and `install-server.sh` is only for a server of your own.
'''


def notes(platform, version):
    with open(os.path.join(ROOT, 'whatsnew.json'), encoding='utf-8-sig') as f:
        entries = json.load(f)
    for e in entries:
        if e.get('platform') == platform and str(e.get('version')) == version:
            return '\n'.join('- ' + str(i).strip() for i in e.get('items') or [] if str(i).strip())
    return ''


def text(tag):
    version = re.sub(r'^v', '', tag.strip())
    news = [(name, notes(app, version)) for app, name in APPS]
    if not any(said for _, said in news):
        raise SystemExit(f'whatsnew.json has nothing for {version}')
    return '\n'.join([FILES.format(v=version)] + [
        f'## New on {name}\n\n{said}\n' for name, said in news if said])


if __name__ == '__main__':
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    sys.stdout.reconfigure(encoding='utf-8')
    print(text(sys.argv[1]))
