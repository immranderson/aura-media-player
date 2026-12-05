"""The Finder action can switch a running share through a private local socket."""

from contextlib import contextmanager, suppress
import os
from pathlib import Path
import socket
import tempfile


class FolderChange(Exception):
    def __init__(self, folder):
        self.folder = folder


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


def read_folder(listener):
    try:
        client, _ = listener.accept()
    except BlockingIOError:
        return None
    with client, client.makefile('rb') as request:
        client.settimeout(1)
        try:
            value = request.read(4097)
            if not value or len(value) > 4096:
                raise ValueError('Invalid folder path')
            folder = resolve_folder(os.fsdecode(value))
            os.close(os.open(folder, os.O_RDONLY | os.O_DIRECTORY))
        except (OSError, ValueError):
            with suppress(OSError):
                client.sendall(b'error')
            return None
        with suppress(OSError):
            client.sendall(b'ok')
        return folder


def switch_running_share(directory, folder):
    try:
        address = (directory / 'folder-control').read_text(encoding='utf-8')
    except FileNotFoundError:
        return False
    if not address.startswith('/tmp/aura-folder-') or not address.endswith('/control.sock'):
        return False
    with socket.socket(socket.AF_UNIX) as client:
        client.settimeout(3)
        try:
            client.connect(address)
        except (FileNotFoundError, ConnectionRefusedError):
            return False
        client.sendall(os.fsencode(folder))
        client.shutdown(socket.SHUT_WR)
        if client.recv(16) != b'ok':
            raise ValueError('Aura Share could not open that folder.')
        return True
