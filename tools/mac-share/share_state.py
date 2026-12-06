"""Per-user shared folders, listening port, and trusted Aura devices for the Mac helper."""

from contextlib import contextmanager
from dataclasses import dataclass
import fcntl
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import uuid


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

@dataclass(frozen=True)
class SharedFolder:
    id: str
    path: Path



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
        folder, port = saved.get('folder'), saved.get('port')
        if "folders" in saved:
            entries = saved["folders"]
            if not isinstance(entries, list):
                raise ValueError('The saved Aura Share folders are invalid.')
            roots = {}
            paths = set()
            for entry in entries:
                if not isinstance(entry, dict):
                    continue
                identifier, path = entry.get("id"), entry.get("path")
                if not isinstance(identifier, str) or not re.fullmatch(r"[0-9a-f]{32}", identifier):
                    continue
                folder_path = Path(path) if isinstance(path, str) else Path("/")
                if not folder_path.is_absolute() or folder_path == Path("/") or folder_path in paths or identifier in roots:
                    continue
                roots[identifier] = SharedFolder(identifier, folder_path)
                paths.add(folder_path)
            self.folders = tuple(roots.values())
            self.legacy_id = saved.get("legacy_id")
        else:
            path = Path(folder) if isinstance(folder, str) else Path("/")
            self.folders = (SharedFolder(uuid.uuid4().hex, path),) if path.is_absolute() and path != Path("/") else ()
            self.legacy_id = self.folders[0].id if self.folders else None
        self.port = port if type(port) is int and 1 <= port <= 65535 else 0
        # Import the original single-device format once. An explicit empty list revokes it.
        partners = saved.get('paired_token_hashes', [saved.get('paired_token_hash')])
        if not isinstance(partners, list):
            raise ValueError('The saved Aura pairings are invalid.')
        self.partners = tuple(dict.fromkeys(
            value for value in partners if isinstance(value, str) and re.fullmatch(r'[0-9a-f]{64}', value)
        ))

    def identity(self):
        if not self.key.exists():
            with tempfile.TemporaryDirectory(dir=self.directory) as staging:
                key = Path(staging) / 'identity.pem'
                subprocess.run(['/usr/bin/openssl', 'genrsa', '-out', str(key), '2048'],
                               check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
                if self.partners:
                    self.save(self.folders, self.port, ())
                key.chmod(0o600)
                key.replace(self.key)
            self.partners = ()
        self.key.chmod(0o600)
        return self.key

    def add(self, path):
        if any(root.path == path for root in self.folders):
            return self.folders
        return self.folders + (SharedFolder(uuid.uuid4().hex, path),)

    def save(self, folders, port, partners):
        # Only the first registration receives legacy, unqualified URLs. Never rebind those to another folder.
        legacy_id = self.legacy_id
        if legacy_id is None and folders:
            legacy_id = folders[0].id
        with tempfile.NamedTemporaryFile(mode='w', encoding='utf-8', dir=self.directory, delete=False) as handle:
            temporary = Path(handle.name)
            try:
                json.dump({'folders': [{'id': root.id, 'path': str(root.path)} for root in folders],
                           'legacy_id': legacy_id, 'port': port, 'paired_token_hashes': partners}, handle)
                handle.flush()
                os.fsync(handle.fileno())
                temporary.replace(self.config)
            finally:
                temporary.unlink(missing_ok=True)
        self.folders, self.legacy_id, self.port, self.partners = folders, legacy_id, port, partners
