"""The built APK on an emulator: a first run set up from a server's key,
connected, carrying traffic, and disconnected.

    python3 .github/phone-test.py <folder with the apk>

The server is this machine, which the emulator knows as 10.0.2.2.
"""
import glob
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

os.makedirs('shots', exist_ok=True)
shots = 0


def sh(cmd, ok=True):
    r = subprocess.run(cmd, shell=True, capture_output=True, text=True, errors='replace')
    if ok and r.returncode:
        raise SystemExit(f'{cmd}\n{r.stdout[-3000:]}\n{r.stderr[-3000:]}')
    return r.stdout.strip()


def adb(cmd):
    return sh(f"adb shell '{cmd}'", ok=False)


def shot(name):
    global shots
    shots += 1
    sh(f'adb exec-out screencap -p > shots/{shots:02d}-{name}.png', ok=False)


def nodes():
    for _ in range(4):
        adb('rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml')
        text = sh('adb exec-out cat /sdcard/ui.xml', ok=False)
        if text.startswith('<?xml'):
            return list(ET.fromstring(text).iter('node'))
        time.sleep(1)
    return []


def find(text, whole=False):
    for n in nodes():
        for v in (n.get('text') or '', n.get('content-desc') or ''):
            if v == text or (not whole and text in v):
                return n
    return None


def give_up(why):
    print('the phone:', adb('ping -c 1 -W 5 example.com 2>&1 | head -2; toybox nc --help 2>&1 | head -20; ip rule | head -20'))
    shot('gave-up')
    print(sh('adb logcat -d -t 2000 | grep -i sabi | tail -40', ok=False)[-5000:])
    raise SystemExit(f"{why}; on screen: {[n.get('text') for n in nodes() if n.get('text')]}")


def wait(text, seconds=60, whole=False):
    end = time.time() + seconds
    while time.time() < end:
        n = find(text, whole)
        if n is not None:
            print('ok   saw', text, flush=True)
            return n
        time.sleep(1)
    give_up(f'never saw {text!r}')


def tap(n):
    x1, y1, x2, y2 = map(int, re.findall(r'\d+', n.get('bounds')))
    adb(f'input tap {(x1 + x2) // 2} {(y1 + y2) // 2}')
    time.sleep(1)


def scroll_to(text, whole=False):
    for _ in range(8):
        n = find(text, whole)
        if n is not None:
            return n
        adb('input swipe 500 1500 500 900 300')
        time.sleep(1)
    give_up(f'no {text!r} after scrolling')


def crashed():
    log = sh('adb logcat -b crash -d', ok=False)
    if 'com.sabi.vpn' in log:
        shot('crash')
        raise SystemExit('the app crashed:\n' + log[-6000:])


sh('sudo bash tunnel/install-server.sh 10.0.2.2')
key = sh('sudo cat /etc/relay/key')

sh('adb install -r ' + glob.glob(sys.argv[1] + '/*.apk')[0])
app = next(p.split(':')[1] for p in adb('pm list packages com.sabi.vpn').split() if ':' in p)
# What the person says yes to in Android's own dialog.
adb(f'appops set {app} ACTIVATE_VPN allow')
adb('logcat -c')
adb(f'am start -W -n {app}/com.sabi.vpn.MainActivity')
n = wait('Skip')
shot('first-run')
tap(n)
n = scroll_to('My own server')
shot('welcome')
tap(n)
wait('Your own tunnel')
scroll_to('Save', whole=True)
field = next(n for n in nodes() if n.get('class') == 'android.widget.EditText')
tap(field)
time.sleep(2)
adb('input swipe 500 1100 500 700 300')
time.sleep(1)
shot('keyboard')
adb('input keyevent 4')
time.sleep(1)
# Typed as from a hardware keyboard: through the one on screen a key of this
# length arrives a word at a time, long after the next tap.
for ime in adb('ime list -s').split():
    adb(f'ime disable {ime}')
field = next(n for n in nodes() if n.get('class') == 'android.widget.EditText')
tap(field)
for i in range(0, len(key), 60):
    adb(f'input text {key[i:i + 60]}')
for _ in range(20):
    if find(key, whole=True) is not None:
        break
    time.sleep(1)
else:
    give_up('the key was not typed whole')
tap(scroll_to('Save', whole=True))
wait('Set up for 10.0.2.2')
shot('key-saved')
tap(scroll_to('Test', whole=True))
wait('Carrying traffic')
shot('tested')

adb('input keyevent 4')
time.sleep(2)
if find('Connect', whole=True) is None:
    adb('input keyevent 4')
tap(wait('Connect', whole=True))
wait('Disconnect', whole=True)
time.sleep(3)
shot('connected')
if 'tun0' not in adb('ip addr'):
    give_up('connected, with no tunnel interface')


def fetch():
    # No curl on this Android; a plain request is enough, and it asks DNS too.
    # Its nc leaves when stdin ends, so stdin is held open for the answer.
    return adb('(printf "GET / HTTP/1.0\\r\\nHost: example.com\\r\\n\\r\\n"; sleep 6) | nc -w 15 example.com 80 2>&1 | head -c 400')


for _ in range(5):
    last = fetch()
    if last.startswith('HTTP/1'):
        break
    time.sleep(2)
else:
    give_up(f'connected, and carried {last!r}')
print('ok   carries traffic', flush=True)
# With the server gone the same request must fail: it was the server that
# carried it, and nothing slips out beside the tunnel.
sh('sudo systemctl stop gost')
time.sleep(2)
last = fetch()
sh('sudo systemctl start gost')
if last.startswith('HTTP/1'):
    give_up('the server was stopped, and a request still got out')
print('ok   nothing gets out past a stopped server', flush=True)
for _ in range(10):
    time.sleep(3)
    if fetch().startswith('HTTP/1'):
        break
else:
    give_up('the server came back, and the phone did not')
print('ok   picks up again when the server is back', flush=True)
crashed()

tap(wait('Disconnect', whole=True))
wait('Connect', whole=True)
time.sleep(2)
if 'tun0' in adb('ip addr'):
    give_up('disconnected, and the interface is still there')
print('ok   disconnects')
shot('disconnected')

# The size of a television, so the picture is of what one shows.
adb('wm size 1080x1920; wm density 320')
adb(f'am start -W -n {app}/com.sabi.vpn.TvActivity')
time.sleep(8)
shot('tv')
crashed()
print('all pass')
