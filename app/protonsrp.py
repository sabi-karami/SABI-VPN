"""The arithmetic of signing in to Proton with a password.

Proton signs in with SRP: the password never leaves this machine, only a
proof worked out from it and from a number the server chose. This is
that proof as Proton computes it (github.com/ProtonVPN/python-proton-core,
proton/session/srp, GPL-3.0), and the check of the one thing in it that has to
be believed: the modulus. A modulus somebody else chose would let them guess
the password from the proof, so Proton signs its own, and a modulus without
that signature is refused here before the password is touched.

Nothing in this file talks to a network or keeps anything.
"""

import base64
import hashlib
import hmac
import os

WIDTH = 256             # bytes: every number here is 2048 bits
G = 2

# Proton's modulus key (python-proton-core, SRP_MODULUS_KEY, fingerprint
# 248097092b458509c508dac0350585c4e9518f26): the Ed25519 point in it.
MODULUS_KEY = bytes.fromhex('16ead65d7c234de9aa8c3ec25e35d5c8a7f4a1fee7f42b662fcbfd7a79338201')


class SrpError(ValueError):
    """What the server sent cannot be used to prove a password."""


# -- Ed25519, only as much of it as checking a signature takes ---------------

_P = 2 ** 255 - 19
_L = 2 ** 252 + 27742317777372353535851937790883648493
_D = -121665 * pow(121666, -1, _P) % _P
_I = pow(2, (_P - 1) // 4, _P)


def _recover_x(y, sign):
    if y >= _P:
        raise SrpError('not a point')
    x2 = (y * y - 1) * pow(_D * y * y + 1, -1, _P) % _P
    x = pow(x2, (_P + 3) // 8, _P)
    if (x * x - x2) % _P:
        x = x * _I % _P
    if (x * x - x2) % _P or (x == 0 and sign):
        raise SrpError('not a point')
    return _P - x if x & 1 != sign else x


def _point(raw):
    n = int.from_bytes(raw, 'little')
    y = n & ((1 << 255) - 1)
    x = _recover_x(y, n >> 255)
    return (x, y, 1, x * y % _P)


def _add(p, q):
    a = (p[1] - p[0]) * (q[1] - q[0]) % _P
    b = (p[1] + p[0]) * (q[1] + q[0]) % _P
    c = 2 * p[3] * q[3] * _D % _P
    d = 2 * p[2] * q[2] % _P
    e, f, g, h = b - a, d - c, d + c, b + a
    return (e * f % _P, g * h % _P, f * g % _P, e * h % _P)


def _times(n, p):
    out = (0, 1, 1, 0)
    while n:
        if n & 1:
            out = _add(out, p)
        p = _add(p, p)
        n >>= 1
    return out


_BY = 4 * pow(5, -1, _P) % _P
_BASE = (_recover_x(_BY, 0), _BY, 1, _recover_x(_BY, 0) * _BY % _P)


def ed25519_ok(key, message, signature):
    if len(key) != 32 or len(signature) != 64:
        return False
    try:
        a, r = _point(key), _point(signature[:32])
    except SrpError:
        return False
    s = int.from_bytes(signature[32:], 'little')
    if s >= _L:
        return False
    h = int.from_bytes(hashlib.sha512(signature[:32] + key + message).digest(),
                       'little') % _L
    left, right = _times(s, _BASE), _add(r, _times(h, a))
    return ((left[0] * right[2] - right[0] * left[2]) % _P == 0
            and (left[1] * right[2] - right[1] * left[2]) % _P == 0)


# -- the signed modulus ------------------------------------------------------


def _packet(raw):
    """(tag, body) of the first OpenPGP packet in raw."""
    head = raw[0]
    if head & 0x40:                                     # new format
        tag, n, at = head & 0x3f, raw[1], 2
        if 192 <= n < 224:
            n, at = ((n - 192) << 8) + raw[2] + 192, 3
        elif n >= 224:
            raise SrpError('a packet this long is no signature')
    else:
        tag, kind = (head >> 2) & 0x0f, head & 3
        if kind == 3:
            raise SrpError('a packet with no length')
        size = 1 << kind
        n, at = int.from_bytes(raw[1:1 + size], 'big'), 1 + size
    return tag, raw[at:at + n]


def _mpi(raw, at):
    size = (int.from_bytes(raw[at:at + 2], 'big') + 7) // 8
    return raw[at + 2:at + 2 + size], at + 2 + size


def open_modulus(armored, key=MODULUS_KEY):
    """The 256 bytes of a clear-signed modulus, once its signature holds."""
    try:
        text = armored.replace('\r\n', '\n')
        _, rest = text.split('-----BEGIN PGP SIGNED MESSAGE-----\n', 1)
        _, rest = rest.split('\n\n', 1)                 # the Hash: header
        body, rest = rest.split('\n-----BEGIN PGP SIGNATURE-----\n', 1)
        signature = rest.split('\n-----END PGP SIGNATURE-----', 1)[0]
        lines = signature.split('\n\n', 1)[-1].split('\n')
        raw = base64.b64decode(''.join(l for l in lines if l
                                       and not l.startswith('=')))
        tag, sig = _packet(raw)
        # Version 4, over a document (binary or text), EdDSA.
        if tag != 2 or sig[0] != 4 or sig[1] not in (0, 1) or sig[2] != 22:
            raise SrpError('not a signature this knows')
        digest = {8: hashlib.sha256, 9: hashlib.sha384,
                  10: hashlib.sha512}[sig[3]]
        hashed = int.from_bytes(sig[4:6], 'big')
        covered = sig[:6 + hashed]
        at = 6 + hashed
        at += 2 + int.from_bytes(sig[at:at + 2], 'big')  # the unsigned half
        at += 2                                          # first bits, a hint
        r, at = _mpi(sig, at)
        s, at = _mpi(sig, at)
        said = '\r\n'.join(l.rstrip(' \t') for l in body.split('\n'))
        seen = digest(said.encode() + covered + b'\x04\xff'
                      + len(covered).to_bytes(4, 'big')).digest()
        good = ed25519_ok(key, seen, r.rjust(32, b'\0') + s.rjust(32, b'\0'))
        modulus = base64.b64decode(body.strip())
    except SrpError:
        raise
    except (ValueError, KeyError, IndexError, AttributeError) as e:
        raise SrpError(f'the modulus could not be read ({e})')
    if not good:
        raise SrpError('the modulus is not signed by Proton')
    if len(modulus) != WIDTH or not modulus[-1] & 0x80:
        raise SrpError('the modulus is not 2048 bits')
    return modulus


# -- the proof ---------------------------------------------------------------


def _hash(data):
    return b''.join(hashlib.sha512(data + bytes([i])).digest()
                    for i in range(4))


def _num(raw):
    return int.from_bytes(raw, 'little')


def _raw(n):
    return n.to_bytes(WIDTH, 'little')


def _hash_password(password, salt, modulus):
    import bcrypt
    plain = b'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/'
    theirs = b'./ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789'
    salt = base64.b64encode((salt + b'proton')[:16]).translate(
        bytes.maketrans(plain, theirs))[:22]
    # bcrypt reads 72 bytes and no more; the library refuses a longer one.
    return _hash(bcrypt.hashpw(password.encode()[:72], b'$2y$10$' + salt)
                 + modulus)


def prove(password, modulus, salt, challenge, version, secret=None):
    """(A, proof, what the server must answer), all bytes."""
    if version not in (3, 4):
        raise SrpError('This account signs in the way Proton did before 2018. '
                       'Sign in once at account.proton.me, then here.')
    n, b = _num(modulus), _num(challenge)
    if len(challenge) != WIDTH or not 1 < b < n - 1:
        raise SrpError('the server\'s number cannot be used')
    k = _num(_hash(_raw(G) + modulus)) % n
    x = _num(_hash_password(password, salt, modulus))
    while True:
        a = _num(secret or os.urandom(32)) | (1 << 255)
        big_a = pow(G, a, n)
        u = _num(_hash(_raw(big_a) + challenge))
        if big_a > 1 and u:
            break
    s = _raw(pow((b - k * pow(G, x, n)) % n, a + u * x, n))
    proof = _hash(_raw(big_a) + challenge + s)
    return _raw(big_a), proof, _hash(_raw(big_a) + proof + s)


def same(a, b):
    return hmac.compare_digest(a, b)
