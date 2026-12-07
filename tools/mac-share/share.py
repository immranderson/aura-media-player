#!/usr/bin/env python3
"""Read-only media sharing over a private IPv4 network."""

import argparse
import base64
import ctypes
from contextlib import contextmanager
from dataclasses import dataclass
import errno
import hashlib
import html
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import ipaddress
import json
import os
from pathlib import Path
import re
import secrets
import socket
import ssl
import stat
import subprocess
import tempfile
import threading
import time
from urllib.parse import parse_qs, urlencode, urlsplit
import webbrowser

from code_pairing import CodePairing
from share_control import handle_share_request, listen_for_folders, menu_request, resolve_folder, running_pairing_page, update_running_share
from share_state import DEFAULT_DIRECTORY, ShareState, exclusive_state

PRIVATE = tuple(ipaddress.ip_network(block) for block in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"))
MEDIA = {
    ".mp4": ("video", "video/mp4"), ".m4v": ("video", "video/mp4"),
    ".mkv": ("video", "video/x-matroska"), ".avi": ("video", "video/x-msvideo"),
    ".webm": ("video", "video/webm"), ".mov": ("video", "video/quicktime"),
    ".ts": ("video", "video/mp2t"), ".mpg": ("video", "video/mpeg"),
    ".mpeg": ("video", "video/mpeg"), ".m2ts": ("video", "video/mp2t"),
    ".mp3": ("audio", "audio/mpeg"), ".flac": ("audio", "audio/flac"),
    ".m4a": ("audio", "audio/mp4"), ".aac": ("audio", "audio/aac"),
    ".wav": ("audio", "audio/wav"), ".ogg": ("audio", "audio/ogg"),
    ".opus": ("audio", "audio/ogg"), ".aiff": ("audio", "audio/aiff"),
}
PAIR_WINDOW = 600
CHUNK = 256 * 1024


def private_ipv4(value):
    address = ipaddress.IPv4Address(value)
    if not any(address in network for network in PRIVATE):
        raise ValueError("Choose a private IPv4 address assigned to this Mac.")
    return str(address)


def detect_host():
    def probe(*command):
        result = subprocess.run(command, capture_output=True, text=True)
        return result.stdout.strip() if result.returncode == 0 else ""

    route = probe("/sbin/route", "-n", "get", "default")
    default = re.search(r"^\s*interface:\s*(\S+)", route, re.M)
    candidates = [default[1]] if default else []
    candidates.extend(probe("/usr/sbin/ipconfig", "getiflist").split())
    for interface in dict.fromkeys(candidates):
        # A VPN can own the default route and even have its own private IPv4.
        # Advertise an address on a LAN interface that the glasses can reach.
        if not re.fullmatch(r"(?:en|bridge|bond|vlan)\d+", interface):
            continue
        address = probe("/usr/sbin/ipconfig", "getifaddr", interface)
        try:
            return private_ipv4(address)
        except ValueError:
            continue
    raise ValueError("Connect your Mac to the same Wi-Fi or Ethernet network as your Aura, "
                     "then choose Start Sharing. A private IPv4 address is required.")


def choose_folder():
    result = subprocess.run(
        ["/usr/bin/osascript", "-e", 'POSIX path of (choose folder with prompt "Choose a media folder to share with Aura")'],
        capture_output=True, text=True,
    )
    return result.stdout.strip() if result.returncode == 0 else None


def certificate(directory, host, identity=None):
    config = directory / "cert.conf"
    config.write_text(f"[req]\ndistinguished_name = name\nprompt = no\nx509_extensions = ext\n"
                      f"[name]\nCN = Aura Mac Share\n[ext]\nsubjectAltName = IP:{host}\n")
    pem, key = directory / "cert.pem", identity or directory / "key.pem"
    key_args = ["-key", str(key)] if identity else ["-newkey", "rsa:2048", "-nodes", "-keyout", str(key)]
    subprocess.run(["/usr/bin/openssl", "req", "-new", "-x509", *key_args,
                    "-days", "365", "-config", str(config), "-out", str(pem)],
                   check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
    public_key = subprocess.check_output(["/usr/bin/openssl", "x509", "-in", str(pem), "-pubkey", "-noout"])
    der_key = subprocess.check_output(["/usr/bin/openssl", "pkey", "-pubin", "-outform", "DER"], input=public_key)
    return pem, key, hashlib.sha256(der_key).hexdigest()


def advertise(host, port, fingerprint):
    library = ctypes.CDLL('/usr/lib/libSystem.B.dylib')
    register = library.DNSServiceRegister
    register.argtypes = [ctypes.POINTER(ctypes.c_void_p), ctypes.c_uint32, ctypes.c_uint32,
                         ctypes.c_char_p, ctypes.c_char_p, ctypes.c_char_p, ctypes.c_char_p,
                         ctypes.c_uint16, ctypes.c_uint16, ctypes.c_char_p, ctypes.c_void_p, ctypes.c_void_p]
    register.restype = ctypes.c_int32
    library.DNSServiceRefDeallocate.argtypes = [ctypes.c_void_p]
    library.DNSServiceRefDeallocate.restype = None
    fields = (b'v=1', f'host={host}'.encode(), f'pin={fingerprint}'.encode())
    txt = b''.join(bytes([len(field)]) + field for field in fields)
    reference = ctypes.c_void_p()
    error = register(ctypes.byref(reference), 0, 0, None, b'_auramedia._tcp', b'local.', None,
                     socket.htons(port), len(txt), txt, None, None)
    if error:
        raise OSError(f'Bonjour registration failed ({error})')
    return lambda: library.DNSServiceRefDeallocate(reference)


class Share(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, address, state, folders, partners, folder_listener):
        self.state = state
        self.folders = folders
        self.roots = {}
        self.partners = partners
        self.folder_listener = folder_listener
        self.offer = None
        self.show_pairing = None
        self.pairing_lock = threading.Lock()
        self.activity_lock = threading.Lock()
        self.last_contact = None
        self.active_streams = 0
        self.last_paired_offer = None
        super().__init__(address, Handler)
        for folder in folders:
            try:
                self.roots[folder.id] = self.open_root(folder.path)
            except OSError:
                # Keep external drives and disconnected folders in the saved library.
                continue

    @staticmethod
    def open_root(path):
        return os.open(path, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)

    def labels(self):
        names = {folder.path.name for folder in self.folders}
        used = set()
        labels = {}
        for folder in self.folders:
            base = folder.path.name
            label = base
            suffix = 2
            if label in used:
                label = f"{base} ({suffix})"
                while label in used or label in names:
                    suffix += 1
                    label = f"{base} ({suffix})"
            labels[folder.id] = label
            used.add(label)
        return labels

    def share_list(self):
        with self.pairing_lock:
            return [{"id": key, "name": name, "kind": "folder"} for key, name in self.labels().items()]

    def authorize_partner(self):
        token = secrets.token_urlsafe(32)
        digest = hashlib.sha256(token.encode()).hexdigest()
        partners = self.partners + (digest,)
        self.state.save(self.folders, self.server_port, partners)
        self.partners = partners
        self.last_paired_offer = self.offer.identifier if self.offer else None
        self.offer = None
        self.note_contact()
        return token

    def authenticated(self, token):
        digest = hashlib.sha256(token.encode()).hexdigest()
        if any(secrets.compare_digest(digest, partner) for partner in self.partners):
            self.note_contact()
            return True
        return False

    def note_contact(self):
        with self.activity_lock:
            self.last_contact = time.time()

    @contextmanager
    def stream_activity(self):
        with self.activity_lock:
            self.active_streams += 1
        try:
            yield
        finally:
            with self.activity_lock:
                self.active_streams -= 1
                self.last_contact = time.time()

    def menu_status(self):
        with self.pairing_lock, self.activity_lock:
            return dict(
                folder_status(self.folders, self.partners), running=True,
                lastContact=self.last_contact, streaming=self.active_streams > 0,
                lastPairedOffer=self.last_paired_offer,
            )

    def stop(self):
        # The local request is handled on the server's polling thread.
        threading.Thread(target=self.shutdown, daemon=True).start()
        return b"stopping"

    def pairing_offer(self):
        if self.show_pairing is None:
            raise ValueError("Pairing page is unavailable.")
        with self.pairing_lock:
            self.offer = self.show_pairing(self.offer)
            return self.offer

    def update_folders(self, path, remove):
        with self.pairing_lock:
            current = next((folder for folder in self.folders if folder.path == path), None)
            if remove:
                if current is None:
                    raise ValueError("This folder is not shared.")
                folders = tuple(folder for folder in self.folders if folder != current)
                self.state.save(folders, self.server_port, self.partners)
                self.folders = folders
                fd = self.roots.pop(current.id, None)
                if fd is not None:
                    os.close(fd)
                print(f"Removed {path.name} from Aura Share.", flush=True)
            else:
                if current is not None and current.id in self.roots:
                    return
                folders = self.state.add(path)
                folder = current or folders[-1]
                fd = self.open_root(path)
                try:
                    self.state.save(folders, self.server_port, self.partners)
                except BaseException:
                    os.close(fd)
                    raise
                self.folders = folders
                self.roots[folder.id] = fd
                print(f"Added {path.name} to Aura Share.", flush=True)

    def service_actions(self):
        if self.folder_listener is not None:
            handle_share_request(self.folder_listener, self.update_folders, {
                b"PAIR\x00": lambda: os.fsencode(self.pairing_offer().page),
                b"STATUS\x00": lambda: json.dumps(self.menu_status()).encode(),
                b"PAIR_DETAILS\x00": lambda: json.dumps(self.pairing_offer().details()).encode(),
                b"STOP\x00": self.stop,
            })

    def media_fd(self, share, path, directory):
        pieces = path.split("/") if path else []
        if len(pieces) > 64 or any(not part or part.startswith(".") or "\x00" in part for part in pieces):
            raise FileNotFoundError()
        with self.pairing_lock:
            key = self.state.legacy_id if share is None else share
            folder = next((folder for folder in self.folders if folder.id == key), None)
            if folder is None:
                raise FileNotFoundError()
            if key not in self.roots:
                self.roots[key] = self.open_root(folder.path)
            current = os.dup(self.roots[key])
            label = self.labels()[key] if directory else None
        try:
            for index, part in enumerate(pieces):
                flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
                if directory or index != len(pieces) - 1:
                    flags |= os.O_DIRECTORY
                next_fd = os.open(part, flags, dir_fd=current)
                os.close(current)
                current = next_fd
            return os.dup(current), label
        finally:
            os.close(current)

    def server_close(self):
        super().server_close()
        with self.pairing_lock:
            for fd in self.roots.values():
                os.close(fd)
            self.roots.clear()

    def get_request(self):
        # Keep TLS handshakes in the worker so a slow client cannot hold up the listener.
        connection, address = super().get_request()
        connection.settimeout(10)
        return connection, address

    def finish_request(self, connection, address):
        if not any(ipaddress.ip_address(address[0]) in network for network in PRIVATE):
            return
        try:
            with self.tls.wrap_socket(connection, server_side=True) as tls:
                tls.settimeout(15)
                super().finish_request(tls, address)
        except (ssl.SSLError, TimeoutError, ConnectionError):
            pass


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        # Pairing credentials, filenames and request paths stay out of the terminal log.
        pass

    def json_response(self, status, payload):
        data = json.dumps(payload, ensure_ascii=True, separators=(",", ":")).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)

    def error(self, status, message):
        self.json_response(status, {"error": message})

    def do_POST(self):
        if self.path not in ("/v1/pair", "/v1/code/start", "/v1/code/finish"):
            return self.error(404, "Not found")
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 1024 or self.headers.get("Transfer-Encoding"):
                self.close_connection = True
                return self.error(400, "Invalid pairing request")
            payload = json.loads(self.rfile.read(length))
            with self.server.pairing_lock:
                response = self.pair(payload)
        except (ValueError, TypeError, KeyError):
            return self.error(400, "Invalid pairing request")
        except OSError:
            return self.error(500, "Could not save the pairing on the Mac")
        if response is None:
            return self.error(403, "Pairing failed or expired. Open Start Aura Share on the Mac for a code.")
        self.json_response(200, response)

    def pair(self, payload):
        offer = self.server.offer
        if offer is None or time.monotonic() >= offer.code_pairing.expires:
            return None
        proof = {}
        if self.path == "/v1/pair":
            code = payload["code"]
            if not isinstance(code, str) or not secrets.compare_digest(offer.qr_code, code.encode("utf-8")):
                return None
        elif self.path == "/v1/code/start":
            return offer.code_pairing.start(payload["publicKey"])
        else:
            server_proof = offer.code_pairing.finish(payload["challenge"], payload["proof"])
            if server_proof is None:
                return None
            proof["proof"] = server_proof
        token = self.server.authorize_partner()
        print("Aura paired. Leave this window open while streaming.", flush=True)
        return dict(proof, token=token, name=socket.gethostname(), folder="Shared folders")

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        scheme, _, token = self.headers.get("Authorization", "").partition(" ")
        if scheme != "Bearer" or not self.server.authenticated(token):
            return self.error(401, "Pair this Aura with the Mac")
        try:
            target = urlsplit(self.path)
            values = parse_qs(target.query, keep_blank_values=True, max_num_fields=2)
            if set(values) - {"path", "share"} or any(len(value) != 1 for value in values.values()):
                raise ValueError()
            share = values.get("share", [None])[0]
            if share is not None and not re.fullmatch(r"[0-9a-f]{32}", share):
                raise ValueError()
            path = values.get("path", [""])[0]
        except ValueError:
            return self.error(400, "Invalid path")
        if target.path == "/v1/shares":
            return self.json_response(200, {"folder": "Shared folders", "items": self.server.share_list()})
        if target.path == "/v1/list":
            return self.list_folder(share, path)
        if target.path == "/v1/media":
            if self.command == "HEAD":
                return self.serve_file(share, path)
            with self.server.stream_activity():
                return self.serve_file(share, path)
        self.error(404, "Not found")

    def list_folder(self, share, path):
        try:
            fd, label = self.server.media_fd(share, path, directory=True)
        except OSError:
            return self.error(404, "Folder unavailable")
        entries = []
        try:
            with os.scandir(fd) as models:
                for entry in models:
                    if entry.name.startswith("."):
                        continue
                    try:
                        if entry.is_dir(follow_symlinks=False):
                            entries.append({"name": entry.name, "kind": "folder"})
                        elif entry.is_file(follow_symlinks=False):
                            match = MEDIA.get(Path(entry.name).suffix.lower())
                            if match:
                                entries.append({"name": entry.name, "kind": match[0], "bytes": entry.stat(follow_symlinks=False).st_size})
                    except OSError:
                        continue
        finally:
            os.close(fd)
        entries.sort(key=lambda entry: (entry["kind"] != "folder", entry["name"].casefold(), entry["name"]))
        self.json_response(200, {"folder": label, "items": entries})

    def serve_file(self, share, path):
        match = MEDIA.get(Path(path).suffix.lower())
        if not match:
            return self.error(404, "Media unavailable")
        try:
            fd, _ = self.server.media_fd(share, path, directory=False)
        except OSError:
            return self.error(404, "Media unavailable")
        with os.fdopen(fd, "rb") as source:
            info = os.fstat(fd)
            if not stat.S_ISREG(info.st_mode):
                return self.error(404, "Media unavailable")
            size = info.st_size
            start, end, status = 0, size - 1, HTTPStatus.OK
            identity = f"{info.st_dev}:{info.st_ino}:{size}:{info.st_mtime_ns}:{info.st_ctime_ns}"
            etag = '"' + hashlib.sha256(identity.encode("ascii")).hexdigest() + '"'
            requested = self.headers.get("Range")
            if self.headers.get("If-Range", etag) != etag:
                requested = None
            if requested is not None:
                window = re.fullmatch(r"bytes=([0-9]{1,19})-([0-9]{0,19})", requested)
                if window:
                    start = int(window[1])
                    end = min(end, int(window[2])) if window[2] else end
                if not window or start > end:
                    self.send_response(416)
                    self.send_header("ETag", etag)
                    self.send_header("Content-Range", f"bytes */{size}")
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                status = HTTPStatus.PARTIAL_CONTENT

            remaining = end - start + 1
            self.send_response(status)
            self.send_header("Content-Type", match[1])
            self.send_header("Content-Length", str(remaining))
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("ETag", etag)
            self.send_header("Cache-Control", "no-store")
            if status == HTTPStatus.PARTIAL_CONTENT:
                self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
            self.end_headers()
            if self.command == "HEAD":
                return
            source.seek(start)
            while remaining:
                data = source.read(min(CHUNK, remaining))
                if not data:
                    self.close_connection = True
                    return
                self.wfile.write(data)
                remaining -= len(data)


def folder_status(folders, partners):
    return {
        "folders": [
            {"id": folder.id, "name": folder.path.name, "path": str(folder.path), "available": folder.path.is_dir()}
            for folder in folders
        ],
        "trustedDevices": len(partners),
    }


def write_qr(directory, payload):
    renderer = Path(__file__).with_name("qr-renderer")
    command = [str(renderer)] if renderer.is_file() else ["/usr/bin/swift", str(Path(__file__).with_name("qr.swift"))]
    try:
        qr = subprocess.check_output(command, input=payload, timeout=90)
        (directory / "pair-qr.png").write_bytes(qr)
    except (OSError, subprocess.SubprocessError):
        print("QR image is unavailable. Use the six-digit code.", flush=True)


def pairing_page(directory, short_code, link):
    (directory / "pair-qr.html").write_text("""<!doctype html><html lang="en"><meta charset="utf-8">
<title>Aura pairing QR code</title><meta name="viewport" content="width=device-width, initial-scale=1">
<style>body{margin:0;background:#111;min-height:100vh;display:grid;place-items:center}
img{width:min(94vw,94vh);height:auto;image-rendering:pixelated}</style>
<img src="pair-qr.png" alt="Aura pairing QR code. Refresh if the image is still being generated."></html>""", encoding="utf-8")
    page = directory / "pair.html"
    page.write_text(f"""<!doctype html><html lang="en"><meta charset="utf-8">
<title>Pair Aura Media Player</title><meta name="viewport" content="width=device-width, initial-scale=1">
<style>
html{{color-scheme:dark}}body{{margin:3rem auto;padding:0 1.25rem;max-width:40rem;font:18px system-ui}}
strong{{display:block;margin:1rem 0;font:bold clamp(42px,12vw,90px) monospace;letter-spacing:.08em}}
textarea{{width:100%;font:15px monospace}}
</style>
<h1>Pair your Aura</h1><p>On Aura, open <b>Mac media</b>, choose this Mac, and enter:</p>
<strong id="pairing-code">{short_code}</strong>
<p>Keep Aura Share running while you watch.</p>
<details><summary>Other ways to pair</summary>
<p><a href="pair-qr.html" target="_blank">Open pairing QR code</a>. It may take a moment to generate.</p>
<p>Or copy this link into the pairing field on Aura.</p>
<textarea readonly rows="3" aria-label="Pairing link">{html.escape(link)}</textarea></details>
<p>The code lasts 10 minutes and pairs one Aura. Reopen <b>Start Aura Share.command</b> for another code after pairing or expiration.</p></html>""", encoding="utf-8")
    return page


@dataclass(frozen=True)
class PairingOffer:
    page: Path
    qr_code: bytes
    code_pairing: CodePairing
    digits: str
    payload: str

    @property
    def identifier(self):
        return self.page.parent.name

    def details(self):
        return {
            "id": self.identifier,
            "code": self.digits,
            "qrPayload": self.payload,
            "remainingSeconds": max(0, int(self.code_pairing.expires - time.monotonic())),
        }


def prepare_pairing(directory, port, host, fingerprint, current=None, generate_qr=True):
    if current and current.code_pairing.attempts and time.monotonic() < current.code_pairing.expires:
        return current
    folder = Path(tempfile.mkdtemp(prefix="pair-", dir=directory))
    code = secrets.token_urlsafe(24)
    link = "aura-media://pair?" + urlencode({"v": "1", "host": host, "port": port, "pin": fingerprint, "code": code})
    packet = b"\x01" + socket.inet_aton(host) + port.to_bytes(2, "big") + bytes.fromhex(fingerprint) + base64.urlsafe_b64decode(code)
    short_code = f"{secrets.randbelow(1_000_000):06d}"
    page = pairing_page(folder, short_code, link)
    expires = time.monotonic() + PAIR_WINDOW
    payload = base64.urlsafe_b64encode(packet)
    offer = PairingOffer(page, code.encode("ascii"), CodePairing(short_code, fingerprint, expires),
                         short_code, payload.decode("ascii"))
    if generate_qr:
        threading.Thread(target=write_qr, args=(folder, payload), daemon=True).start()
    return offer


def show_page(page, no_browser):
    print(f"Pairing page: {page}", flush=True)
    if not no_browser:
        webbrowser.open(page.as_uri())


def run_share(args, state, folder_listener):
    folders = state.add(args.folder) if args.folder is not None else state.folders
    if not folders:
        if args.menu_server:
            raise ValueError("Add a media folder before starting Aura Share.")
        selected = choose_folder()
        if selected is None:
            return
        folders = state.add(resolve_folder(selected))
    host = private_ipv4(args.host) if args.host else detect_host()
    key = state.identity()
    partners = () if args.reset_pairing else state.partners
    requested_port = state.port if args.port is None else args.port

    with tempfile.TemporaryDirectory(prefix="aura-share-") as temp:
        directory = Path(temp)
        pem, key, fingerprint = certificate(directory, host, key)
        try:
            server = Share((host, requested_port), state, folders, partners, folder_listener)
        except OSError as error:
            if args.port is not None or error.errno != errno.EADDRINUSE:
                raise
            server = Share((host, 0), state, folders, partners, folder_listener)
        with server:
            server.tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            server.tls.minimum_version = ssl.TLSVersion.TLSv1_2
            server.tls.load_cert_chain(pem, key)
            state.save(folders, server.server_port, partners)
            server.show_pairing = lambda current: prepare_pairing(
                directory, server.server_port, host, fingerprint, current,
            )
            try:
                unregister = advertise(host, server.server_port, fingerprint)
            except OSError as error:
                unregister = None
                print(f"{error}. Automatic Mac discovery is unavailable.", flush=True)
            print(f"Sharing {len(folders)} folder(s) at {host}:{server.server_port}", flush=True)
            print("Press Control-C to stop sharing.", flush=True)
            try:
                if not args.menu_server:
                    show_page(server.pairing_offer().page, args.no_browser)
                server.serve_forever()
            except KeyboardInterrupt:
                pass
            finally:
                if unregister is not None:
                    unregister()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    folders = parser.add_mutually_exclusive_group()
    folders.add_argument("folder", nargs="?", help="Add a folder to the shared library.")
    folders.add_argument("--choose-folder", action="store_true", help="Choose another folder to add.")
    folders.add_argument("--remove-folder", help="Stop sharing a folder and forget it.")
    folders.add_argument("--list-folders", action="store_true", help="List saved folders.")
    folders.add_argument("--add-folder", help="Save a folder or add it to the running library.")
    menu = parser.add_mutually_exclusive_group()
    menu.add_argument("--menu-server", action="store_true", help=argparse.SUPPRESS)
    menu.add_argument("--menu-status", action="store_true", help=argparse.SUPPRESS)
    menu.add_argument("--menu-pair", action="store_true", help=argparse.SUPPRESS)
    menu.add_argument("--menu-stop", action="store_true", help=argparse.SUPPRESS)
    parser.add_argument("--reset-pairing", action="store_true", help="Revoke all paired devices and show a new code.")
    parser.add_argument("--host", help="Private IPv4 address assigned to this Mac")
    parser.add_argument("--port", type=int, help="Listening port. Defaults to the previous port when available.")
    parser.add_argument("--state-dir", type=Path, default=DEFAULT_DIRECTORY, help="Use a different share settings directory.")
    parser.add_argument("--no-browser", action="store_true", help="Print the pairing page path without opening it.")
    args = parser.parse_args()
    directory = args.state_dir.expanduser()
    if args.menu_status:
        status = menu_request(directory, 'STATUS')
        if status is None:
            state = ShareState(directory)
            status = json.dumps(dict(folder_status(state.folders, state.partners), running=False, streaming=False))
        print(status)
        return
    if args.menu_pair:
        details = menu_request(directory, 'PAIR_DETAILS')
        if details is None:
            raise ValueError("Start sharing before pairing an Aura.")
        print(details)
        return
    if args.menu_stop:
        menu_request(directory, 'STOP')
        return
    if args.add_folder:
        path = resolve_folder(args.add_folder)
        if not update_running_share(directory, path):
            with exclusive_state(directory) as state:
                state.save(state.add(path), state.port, state.partners)
        return
    if args.list_folders:
        for folder in ShareState(directory).folders:
            print(folder.path)
        return
    if args.remove_folder:
        path = Path(args.remove_folder).expanduser().resolve()
        if not update_running_share(directory, path, remove=True):
            with exclusive_state(directory) as state:
                folders = tuple(root for root in state.folders if root.path != path)
                if len(folders) == len(state.folders):
                    raise ValueError("This folder is not shared.")
                state.save(folders, state.port, state.partners)
        return
    if args.choose_folder:
        args.folder = choose_folder()
        if args.folder is None:
            return
    if args.folder is not None:
        args.folder = resolve_folder(args.folder)
        if not args.reset_pairing and update_running_share(directory, args.folder):
            return
    if not args.menu_server and args.folder is None and not args.reset_pairing and args.host is None and args.port is None:
        page = running_pairing_page(directory)
        if page is not None:
            show_page(page, args.no_browser)
            return
    with exclusive_state(directory) as state:
        with listen_for_folders(state.directory) as listener:
            run_share(args, state, listener)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        raise SystemExit(f"Aura Share could not start: {error}")
