"""Per-user folder, listening port, and paired Aura for the Mac helper."""

from contextlib import contextmanager
import fcntl
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile


DEFAULT_DIRECTORY = Path.home() / 'Library' / 'Application Support' / 'Aura Media Player' / 'Share'


@contextmanager
def exclusive_state(directory):
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    directory.chmod(0o700)
    with (directory / 'running.lock').open('a') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError as error:
            raise ValueError('Aura Share is already running. Press Control-C in its Terminal window first.') from error
        yield ShareState(directory)


class ShareState:
    def __init__(self, directory):
        self.directory = directory
        self.config = directory / 'share.json'
        self.key = directory / 'identity.pem'
        try:
            saved = json.loads(self.config.read_text(encoding='utf-8'))
        except FileNotFoundError:
            saved = {}
        if not isinstance(saved, dict):
            raise ValueError('The saved Aura Share settings are invalid.')
        folder, port, partner = saved.get('folder'), saved.get('port'), saved.get('paired_token_hash')
        self.folder = Path(folder) if isinstance(folder, str) else None
        self.port = port if type(port) is int and 1 <= port <= 65535 else 0
        self.partner = partner if isinstance(partner, str) and re.fullmatch(r'[0-9a-f]{64}', partner) else None

    def identity(self):
        if not self.key.exists():
            with tempfile.TemporaryDirectory(dir=self.directory) as staging:
                key = Path(staging) / 'identity.pem'
                subprocess.run(['/usr/bin/openssl', 'genrsa', '-out', str(key), '2048'],
                               check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
                if self.partner:
                    self.save(self.folder, self.port, None)
                key.chmod(0o600)
                key.replace(self.key)
            self.partner = None
        self.key.chmod(0o600)
        return self.key

    def save(self, folder, port, partner):
        with tempfile.NamedTemporaryFile(mode='w', encoding='utf-8', dir=self.directory, delete=False) as handle:
            temporary = Path(handle.name)
            try:
                json.dump({'folder': str(folder) if folder is not None else None,
                           'port': port, 'paired_token_hash': partner}, handle)
                handle.flush()
                os.fsync(handle.fileno())
                temporary.replace(self.config)
            finally:
                temporary.unlink(missing_ok=True)
        self.folder, self.port, self.partner = folder, port, partner
