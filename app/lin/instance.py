"""oneinstance.py for Linux: one copy of the app per signed-in user.

A locked file is the claim - the system lets go of it however the process
ends - and a socket beside it is how a second copy asks the first to come
forward before it leaves.
"""

import fcntl
import os
import socket
import threading

import paths

_held = []


def _place(name):
    folder = os.environ.get('XDG_RUNTIME_DIR') or paths.STATE_DIR
    os.makedirs(folder, exist_ok=True)
    return os.path.join(folder, ('relay-demo.' if paths.DEMO else 'relay.') + name)


def claim():
    """True if this is the only copy, and it now holds the claim. Anything
    going wrong answers True: a second window is a nuisance, an app that will
    not open is worse."""
    try:
        lock = open(_place('lock'), 'w', encoding='ascii')
    except OSError:
        return True
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        lock.close()
        try:
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
                s.settimeout(3)
                s.connect(_place('sock'))
                s.sendall(b'show')
            return False
        except OSError:
            return True
    _held.append(lock)
    return True


def listen(on_show, stop):
    if not _held:
        return
    path = _place('sock')
    try:
        os.unlink(path)
    except OSError:
        pass
    try:
        door = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        door.bind(path)
        door.listen(4)
        door.settimeout(0.5)
    except OSError:
        return

    def wait():
        while not stop.is_set():
            try:
                door.accept()[0].close()
            except OSError:
                continue
            try:
                on_show()
            except Exception:
                pass
        door.close()

    threading.Thread(target=wait, daemon=True).start()
