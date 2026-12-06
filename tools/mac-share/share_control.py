"""Handle requests from the Mac launcher and Finder through a private local socket."""

from contextlib import contextmanager, suppress
import os
from pathlib import Path
import socket
import tempfile


def resolve_folder(path):
    folder = Path(path).expanduser().resolve(strict=True)
    if folder == Path('/') or not folder.is_dir():
        raise ValueError('Choose a specific media folder.')
    return folder


@contextmanager
def listen_for_folders(directory):
    address = directory / 'folder-control'
    # macOS limits Unix socket paths to 103 bytes. The state directory may be longer.
    with tempfile.TemporaryDirectory(prefix='aura-folder-', dir='/tmp') as temp:
        path = Path(temp) / 'control.sock'
        with socket.socket(socket.AF_UNIX) as listener:
            listener.bind(str(path))
            listener.listen(4)
            listener.setblocking(False)
            address.write_text(str(path), encoding='utf-8')
            try:
                yield listener
            finally:
                address.unlink(missing_ok=True)


def handle_share_request(listener, update, commands):
    try:
        client, _ = listener.accept()
    except BlockingIOError:
        return
    with client, client.makefile('rb') as request:
        client.settimeout(1)
        try:
            value = request.read(4097)
            if not value or len(value) > 4096:
                raise ValueError('Invalid folder path')
            if value in commands:
                reply = b'ok\n' + commands[value]()
            else:
                # Keep the raw-path message for existing Finder Quick Actions.
                remove = value.startswith(b'REMOVE\x00')
                path = os.fsdecode(value[7:] if remove else value)
                folder = Path(path).expanduser().resolve() if remove else resolve_folder(path)
                update(folder, remove)
                reply = b'ok'
        except (OSError, ValueError):
            reply = b'error'
        with suppress(OSError):
            client.sendall(reply)


def request_running_share(directory, message):
    try:
        address = (directory / 'folder-control').read_text(encoding='utf-8')
    except FileNotFoundError:
        return None
    if not address.startswith('/tmp/aura-folder-') or not address.endswith('/control.sock'):
        return None
    with socket.socket(socket.AF_UNIX) as client:
        client.settimeout(3)
        try:
            client.connect(address)
        except (FileNotFoundError, ConnectionRefusedError):
            return None
        client.sendall(message)
        client.shutdown(socket.SHUT_WR)
        with client.makefile('rb') as response:
            return response.read(262_145)


def update_running_share(directory, folder, remove=False):
    response = request_running_share(directory, (b'REMOVE\x00' if remove else b'') + os.fsencode(folder))
    if response is None:
        return False
    if response != b'ok':
        raise ValueError('Aura Share could not update that folder.')
    return True


def running_pairing_page(directory):
    response = request_running_share(directory, b'PAIR\x00')
    if response is None:
        return None
    if not response.startswith(b'ok\n') or len(response) > 4096:
        raise ValueError('Stop the older Aura Share with Control-C once, then open Start Aura Share again.')
    path = Path(os.fsdecode(response[3:]))
    if not path.is_absolute() or path.name != 'pair.html':
        raise ValueError('Aura Share returned an invalid pairing page.')
    return path


def menu_request(directory, command):
    response = request_running_share(directory, command.encode('ascii') + b'\x00')
    if response is None:
        return None
    if not response.startswith(b'ok\n') or len(response) > 262_144:
        raise ValueError('The running helper could not handle this request. Reopen Aura Share.')
    return response[3:].decode('utf-8')
