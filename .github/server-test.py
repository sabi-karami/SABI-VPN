"""The server's installer, run for real, and every way into what it sets up.

    python3 .github/server-test.py

For a throwaway machine with systemd: it installs the server on this one, at
127.0.0.1. Needs relay-tunnel at /tmp/relay-tunnel (mobile/core).
"""
import base64
import json
import os
import subprocess
import sys
import time
import urllib.parse

sys.path[:0] = ['app', 'core']
bad = []


def sh(cmd, ok=True):
    r = subprocess.run(cmd, shell=True, capture_output=True, text=True)
    if ok and r.returncode:
        raise SystemExit(f'{cmd}\n{r.stdout[-3000:]}\n{r.stderr[-3000:]}')
    return r.stdout.strip()


def key(path):
    raw = sh(f'sudo cat {path}').split('://', 1)[1]
    return json.loads(base64.urlsafe_b64decode(raw + '=' * (-len(raw) % 4)))


def check(what, good, detail=''):
    print('ok  ' if good else 'FAIL', what, '' if good else detail, flush=True)
    if not good:
        bad.append(what)


def code(proxy, url='https://example.com/', auth=''):
    return sh(f"curl -s -o /dev/null -m 20 -w '%{{http_code}}' -x {proxy} {auth} {url}", ok=False)


def background(cmd, **env):
    p = subprocess.Popen(cmd, shell=True, env={**os.environ, **env}, stdout=subprocess.DEVNULL,
                         stderr=subprocess.DEVNULL, start_new_session=True)
    time.sleep(3)
    return p


def relay(k, port, pin=None, password=None):
    return background(f"/tmp/relay-tunnel -domain 127.0.0.1 -port {k.get('port', 443)} -pin {pin or k['pin']}"
                      f" -single {port} -multi {port + 1} -bulk {port + 2}",
                      RELAY_TUNNEL_PASSWORD=password or k['pw'])


def client(outbound, port):
    path = f'/tmp/client-{port}.json'
    with open(path, 'w') as f:
        json.dump({'inbounds': [{'type': 'mixed', 'listen': '127.0.0.1', 'listen_port': port}],
                   'outbounds': [outbound]}, f)
    return background(f'sing-box run -c {path}')


install = 'sudo bash tunnel/install-server.sh 127.0.0.1'
sh(install + ' --guest')
owner = sh('sudo cat /etc/relay/key')
link = sh('sudo cat /etc/relay/guest.link')
k, g = key('/etc/relay/key'), key('/etc/relay/guest.key')
units = sh('systemctl is-active nginx gost sing-box gost-guest sing-box-guest relay-guest-fw', ok=False)
check('every service is up', set(units.split()) == {'active'}, units)

print("the owner, with the apps' own client")
relay(k, 9190)
check('single carries', code('http://127.0.0.1:9190') == '200')
check('bulk carries', code('http://127.0.0.1:9192') == '200')
relay(k, 9290, pin='0' * 64)
check('another certificate is refused', code('http://127.0.0.1:9290') != '200')
relay(k, 9390, password='wrong')
check('a wrong password is refused', code('http://127.0.0.1:9390') != '200')
ss = k['ss']
client({'type': 'shadowsocks', 'server': '127.0.0.1', 'server_port': ss['port'],
        'method': ss['method'], 'password': ss['password']}, 9490)
check('Shadowsocks carries', code('http://127.0.0.1:9490') == '200')

print('the provider exit, from the server')
import tunnel  # noqa: E402

background('gost -L https://127.0.0.1:19999')
api = f"curl -s -m 10 -k -u relay:{k['apw']} https://127.0.0.1/api/config/chains/loc-1"


def exit_says(tls):
    body = tunnel.Tunnel._chain_body('loc-1', '127.0.0.1', 'u', 'p', 'x', 19999, 'de-fra.prod.surfshark.com')
    if tls:
        body['hops'][0]['nodes'][0]['dialer']['tls'] = tls
    with open('/tmp/body.json', 'w') as f:
        json.dump(body, f)
    sh(api + " -X PUT -H 'Content-Type: application/json' -d @/tmp/body.json")
    return code('http://127.0.0.1:10101', auth=f"-U relay:{k['pw']}")


check('unchecked, a made-up exit is believed (so the next line means something)',
      exit_says({'secure': False}) == '200')
check('checked, a made-up exit gets nothing', exit_says(None) != '200')

print('a guest')
u = urllib.parse.urlparse(link)
q = dict(urllib.parse.parse_qsl(u.query))
client({'type': 'vless', 'server': '127.0.0.1', 'server_port': u.port, 'uuid': u.username, 'flow': q['flow'],
        'tls': {'enabled': True, 'server_name': q['sni'], 'utls': {'enabled': True, 'fingerprint': 'chrome'},
                'reality': {'enabled': True, 'public_key': q['pbk'], 'short_id': q['sid']}}}, 9590)
check('the link carries', code('http://127.0.0.1:9590') == '200')
says = code('http://127.0.0.1:9590', 'http://127.0.0.1:18080/api/config')
check('it does not reach the API on this server', says in ('000', '502', '503'), says)
relay(g, 9690)
check('the key carries', code('http://127.0.0.1:9690') == '200')
says = sh(f"curl -s -o /dev/null -w '%{{http_code}}' -k -u relay:{g['apw']} https://127.0.0.1/api/config", ok=False)
check('the key opens no API', says == '401', says)

print('run again')
sh(install + ' --guest')
check("the owner's key stays", sh('sudo cat /etc/relay/key') == owner)
check('the guest link stays', sh('sudo cat /etc/relay/guest.link') == link)
sh(install + ' --new-guest')
check('a new guest link replaces the old one', sh('sudo cat /etc/relay/guest.link') != link)
check("and the owner's key still stays", sh('sudo cat /etc/relay/key') == owner)
check('the old guest link is shut', code('http://127.0.0.1:9590') != '200')

print(', '.join(bad) + ' failed' if bad else 'all pass')
raise SystemExit(1 if bad else 0)
