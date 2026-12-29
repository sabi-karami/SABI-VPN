#!/usr/bin/env python3
"""Sharing the connection: what the switch, the port and the list of devices do.

The real Api and Engine with the demo's worker, proxy setting and firewall in
place of the real ones, so nothing is opened, moved or asked for.
"""

import atexit
import json
import os
import shutil
import tempfile

import paths

STATE = tempfile.mkdtemp(prefix='relay-share-')
atexit.register(shutil.rmtree, STATE, ignore_errors=True)
paths.STATE_DIR = STATE

import demo                                                    # noqa: E402
import engine                                                  # noqa: E402
import main                                                    # noqa: E402

FAILED = []


def check(what, ok, got=''):
    print(('  ok    ' if ok else '  FAIL  ') + what + ('' if ok else f'   {got!r}'))
    if not ok:
        FAILED.append(what)


demo._install_engine(engine, engine.px)
demo.time.sleep = lambda s: None
main.winproxy.SystemProxy = demo.FakeSystemProxy
main.save_settings = lambda data: None
SPAWNED, ASKED = [], []
real_spawn = engine.Engine._spawn


def spawn(self, *a, **k):
    SPAWNED.append((self.port, self.listen_host()))
    return real_spawn(self, *a, **k)


engine.Engine._spawn = spawn


def a_copy(up=True, rules=(), refuse=False, **settings):
    """An Api as it stands with these settings, connected or not."""
    main.load_settings = lambda: dict(settings)
    api = main.Api()
    api._emit = lambda *a: None
    api._engine.tun = demo.FakeTun()
    have = set(rules)

    def change(action, port, timeout=180, drop=None):
        ASKED.append((action, port, drop))
        if refuse:
            return False, 'Administrator rights were refused.'
        have.discard(drop)
        (have.add if action == 'add' else have.discard)(port)
        return True, ''

    engine.change_firewall = change
    engine.probe_network = lambda port, fresh=False: {
        'rule': port in have, 'found': port in have,
        'adapters': [{'ip': '192.168.1.23', 'alias': 'Wi-Fi', 'category': 'Private'}]}
    engine.port_holder = lambda port, host='127.0.0.1': None
    if up:
        api._engine.exit_info = {'ip': '1.2.3.4', 'host': 'x.prod.surfshark.com'}
        api._engine._demo_rec = {'pid': os.getpid(), 'ip': '1.2.3.4', 'name': 'x', 'since': 0,
                                 'host': api._engine.listen_host(), 'port': api._engine.port}
    SPAWNED.clear()
    ASKED.clear()
    return api, have


def written():
    with open(engine.guests_path(), encoding='utf-8') as f:
        return json.load(f)


api, _ = a_copy(port=8877, lanSharePassword='plain:old-password')
check('the password of an older copy is forgotten', 'lanSharePassword' not in api._settings)
check('...and nobody is in', written() == {'in': [], 'out': []}, written())
r = api.setLanShare(True, '8877')
check('turned on, listening on the network',
      r['ok'] and r['lanShare'] and SPAWNED == [(8877, paths.LAN_HOST)], (r, SPAWNED))
check('...with one rule', ASKED == [('add', 8877, None)], ASKED)
r = api.saveLanShare('9050')
check('another port: one restart, on the new one',
      r['ok'] and r['port'] == 9050 and SPAWNED[1:] == [(9050, paths.LAN_HOST)], (r, SPAWNED))
check('...one prompt, which also takes the old rule away',
      ASKED[1:] == [('add', 9050, 8877)], ASKED)
check('...and still sharing', api._engine.lan_share and api._engine.lan_listening()
      and api._settings['port'] == 9050)

A = {'id': 'mac:aa|192.168.1.37', 'ip': '192.168.1.37', 'kind': 'Android', 'at': 1}
B = {'id': 'ip:192.168.1.38', 'ip': '192.168.1.38', 'kind': '', 'at': 2}
engine.Engine.lan_asking = lambda self: [A, B]
engine.Engine.lan_clients = lambda self: ['192.168.1.37']
restarts = len(SPAWNED)
check('two at the door', api.lanShareState()['asking'] == [A, B], api.lanShareState())
r = api.answerLanGuest(A['id'], True)
check('one let in: the worker is told', r['ok'] and written() == {'in': [A['id']], 'out': []}, written())
check('...it is on the list, using it, and no longer asked about',
      r['guests'] == [{'id': A['id'], 'ip': A['ip'], 'kind': 'Android', 'ok': True, 'now': True}]
      and api.lanShareState()['asking'] == [B], r)
api.answerLanGuest(B['id'], False)
check('the other turned away', written() == {'in': [A['id']], 'out': [B['id']]}, written())
api.answerLanGuest(B['id'], True)
check('...and let in after all', written() == {'in': [A['id'], B['id']], 'out': []}, written())
r = api.answerLanGuest('mac:zz|192.168.1.99', True)
check('one that never asked cannot be let in', not r['ok'] and len(written()['in']) == 2, r)
api.forgetLanGuest(A['id'])
check('removed: out, and asked about again', written()['in'] == [B['id']]
      and api.lanShareState()['asking'] == [A], written())
check('nothing was restarted for any of it', len(SPAWNED) == restarts)
api.answerLanGuest(A['id'], True)
r = api.setLanShare(False)
check('off: back to this PC alone, and the rule for the port in use goes',
      r['ok'] and not api._engine.lan_listening() and ASKED[2:] == [('remove', 9050, None)],
      (r, ASKED))
check('...one known by its address alone is forgotten, the other is not',
      written() == {'in': [A['id']], 'out': []}, written())
check('...and nobody is asked about while it is off', api.lanShareState()['asking'] == [])

api, _ = a_copy(port=8877)
r = api.setLanShare(True, 9050)
check('turned on with a new port: one restart', r['ok'] and r['port'] == 9050
      and SPAWNED == [(9050, paths.LAN_HOST)] and ASKED == [('add', 9050, None)],
      (r, SPAWNED, ASKED))

api, have = a_copy(refuse=True, lanShare=True, rules={8877}, port=8877)
r = api.saveLanShare(9050)
check('the prompt refused: nothing changed', not r['ok'] and r['lanShare'] and not SPAWNED
      and api._engine.port == 8877 and have == {8877}, (r, SPAWNED, have))

api, _ = a_copy(lanShare=True, rules={8877}, port=8877)
engine.port_holder = lambda port, host='127.0.0.1': {'pid': 1}
r = api.saveLanShare(9050)
check('a port in use: said before anybody is asked', r.get('badPort') and not ASKED
      and not SPAWNED and api._engine.lan_share, r)
api._multi.slots = lambda: [{'port': 9100}]
r = api.setLanShare(True, 9100)
check('...and so is one of Multi connection\'s', r.get('badPort') and not ASKED, r)
r = api.setLanShare(True, 'abc')
check('...and one that is no port', r.get('badPort') and not ASKED, r)

api, _ = a_copy(up=False, port=8877)
r = api.saveLanShare('9050')
check('off: kept for later, and nothing is opened', r['ok'] and not r['lanShare']
      and api._engine.port == 9050 and not ASKED and not SPAWNED, (r, ASKED))
check('...and the address is there before it is on',
      api.lanShareState()['addrs'] == ['192.168.1.23'] and not api.lanShareState()['on'])

# A cable that is Private and a Wi-Fi that is Public, on one router: the
# Wi-Fi's address was the one shown, and nobody could reach it.
cable = {'ip': '192.168.100.4', 'prefix': 24, 'alias': 'Ethernet', 'category': 'Private'}
wifi = {'ip': '192.168.100.5', 'prefix': 24, 'alias': 'Wi-Fi', 'category': 'Public'}
check('the address shown is one Windows lets in',
      [a[0] for a in engine.usable_lan_adapters([wifi, cable])] == ['192.168.100.4'])
check('...with nothing to say about the other, on the same network',
      engine.shut_lan_adapters([wifi, cable]) == [])
check('...and its name where it is another network',
      engine.shut_lan_adapters([dict(wifi, ip='192.168.8.5'), cable]) == ['Wi-Fi'])
check('two that are open: the Wi-Fi first', [a[0] for a in engine.usable_lan_adapters(
    [cable, dict(wifi, category='Private')])] == ['192.168.100.5', '192.168.100.4'])
check('only a Public one: shown, and said to be blocked',
      [a[0] for a in engine.usable_lan_adapters([wifi])] == ['192.168.100.5']
      and engine.firewall_verdict({'rule': True, 'adapters': [wifi]}) == 'public-network')

wide = paths.worker_argv('1.2.3.4', 'x', 8877, 'a', listen=paths.LAN_HOST)
check('the worker is told where the answers are', wide[wide.index('--guests') + 1] == engine.guests_path())
check('...only when it is shared', '--guests' not in paths.worker_argv('1.2.3.4', 'x', 8877, 'a'))

# Both systems' firewall take the port that is being left.
if os.name == 'nt':
    import importlib
    ran = []
    fresh = importlib.reload(engine)
    fresh.run_elevated = lambda script, tag, **k: (ran.append(script), (True, ''))[1]
    fresh.change_firewall('add', 9050, drop=8877)
    check('Windows: both rules in one script', len(ran) == 1
          and ran[0].index("(8877)' ") < ran[0].index('New-NetFirewallRule')
          and "'SABI-VPN LAN share (9050)' -Direction Inbound" in ran[0], ran)

print()
print('all pass' if not FAILED else f'{len(FAILED)} failed')
raise SystemExit(1 if FAILED else 0)
