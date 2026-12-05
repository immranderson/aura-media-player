#!/usr/bin/env python3
"""Read-only media sharing over a private IPv4 network. One Aura per run."""

import argparse
import base64
import ctypes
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
from share_control import FolderChange, listen_for_folders, read_folder, resolve_folder
from share_state import DEFAULT_DIRECTORY, exclusive_state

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
    route = subprocess.check_output(["/sbin/route", "-n", "get", "default"], text=True)
    interface = re.search(r"^\s*interface:\s*(\S+)", route, re.M)
    if not interface:
        raise ValueError("Connect the Mac to your local network, or pass --host.")
    return private_ipv4(subprocess.check_output(["/usr/sbin/ipconfig", "getifaddr", interface[1]], text=True).strip())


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

    def __init__(self, address, folder, paired_token_hash=None, save_partner=None, folder_listener=None):
        self.folder = folder.name
        self.root = folder
        self.root_fd = os.open(folder, os.O_RDONLY | os.O_DIRECTORY)
        self.offer = {secrets.token_urlsafe(24): time.monotonic() + PAIR_WINDOW}
        self.session_token = secrets.token_urlsafe(32)
        self.paired_token_hash = paired_token_hash
        self.save_partner = save_partner
        self.folder_listener = folder_listener
        self.code_pairing = None
        self.pairing_lock = threading.Lock()
        self.closing = False
        try:
            super().__init__(address, Handler)
        except OSError:
            self.server_close()
            raise

    def service_actions(self):
        if self.folder_listener is not None:
            folder = read_folder(self.folder_listener)
            if folder is not None and folder != self.root:
                with self.pairing_lock:
                    self.closing = True
                raise FolderChange(folder)

    def media_fd(self, path, directory):
        pieces = path.split("/") if path else []
        if len(pieces) > 64 or any(not part or part.startswith(".") or "\x00" in part for part in pieces):
            raise FileNotFoundError()
        current = os.dup(self.root_fd)
        try:
            for index, part in enumerate(pieces):
                flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
                if directory or index != len(pieces) - 1:
                    flags |= os.O_DIRECTORY
                next_fd = os.open(part, flags, dir_fd=current)
                os.close(current)
                current = next_fd
            return os.dup(current)
        finally:
            os.close(current)

    def server_close(self):
        super().server_close()
        if self.root_fd is not None:
            os.close(self.root_fd)
            self.root_fd = None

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
                response = None if self.server.closing or self.server.paired_token_hash else self.pair(payload)
        except (ValueError, TypeError, KeyError):
            return self.error(400, "Invalid pairing request")
        except OSError:
            return self.error(500, "Could not save the pairing on the Mac")
        if response is None:
            return self.error(403, "Pairing failed or expired. Check the code or restart Aura Share on the Mac.")
        self.json_response(200, response)

    def pair(self, payload):
        proof = {}
        if self.path == "/v1/pair":
            expires = self.server.offer.pop(payload["code"], 0)
            if time.monotonic() >= expires:
                return None
        elif self.server.code_pairing is None:
            return None
        elif self.path == "/v1/code/start":
            return self.server.code_pairing.start(payload["publicKey"])
        else:
            server_proof = self.server.code_pairing.finish(payload["challenge"], payload["proof"])
            if server_proof is None:
                return None
            proof["proof"] = server_proof
        partner = hashlib.sha256(self.server.session_token.encode()).hexdigest()
        if self.server.save_partner:
            self.server.save_partner(partner)
        self.server.paired_token_hash = partner
        self.server.offer.clear()
        self.server.code_pairing = None
        print("Aura paired. Leave this window open while streaming.", flush=True)
        return dict(proof, token=self.server.session_token, name=socket.gethostname(), folder=self.server.folder)

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        scheme, _, token = self.headers.get("Authorization", "").partition(" ")
        found = hashlib.sha256(token.encode()).hexdigest()
        if scheme != "Bearer" or not self.server.paired_token_hash or not secrets.compare_digest(found, self.server.paired_token_hash):
            return self.error(401, "Pair this Aura with the Mac")
        try:
            target = urlsplit(self.path)
            values = parse_qs(target.query, keep_blank_values=True, max_num_fields=1)
            path = values.get("path", [""])[0]
        except ValueError:
            return self.error(400, "Invalid path")
        if target.path == "/v1/list":
            return self.list_folder(path)
        if target.path == "/v1/media":
            return self.serve_file(path)
        self.error(404, "Not found")

    def list_folder(self, path):
        try:
            fd = self.server.media_fd(path, directory=True)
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
                                entries.append({"name": entry.name, "kind": match[0]})
                    except OSError:
                        continue
        finally:
            os.close(fd)
        entries.sort(key=lambda entry: (entry["kind"] != "folder", entry["name"].casefold(), entry["name"]))
        self.json_response(200, {"folder": self.server.folder, "items": entries})

    def serve_file(self, path):
        match = MEDIA.get(Path(path).suffix.lower())
        if not match:
            return self.error(404, "Media unavailable")
        try:
            fd = self.server.media_fd(path, directory=False)
        except OSError:
            return self.error(404, "Media unavailable")
        with os.fdopen(fd, "rb") as source:
            info = os.fstat(fd)
            if not stat.S_ISREG(info.st_mode):
                return self.error(404, "Media unavailable")
            size = info.st_size
            start, end, status = 0, size - 1, HTTPStatus.OK
            requested = self.headers.get("Range")
            if requested is not None:
                window = re.fullmatch(r"bytes=([0-9]{1,19})-([0-9]{0,19})", requested)
                if window:
                    start = int(window[1])
                    end = min(end, int(window[2])) if window[2] else end
                if not window or start > end:
                    self.send_response(416)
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


def write_qr(directory, payload):
    qr_script = Path(__file__).with_name("qr.swift")
    try:
        qr = subprocess.check_output(["/usr/bin/swift", str(qr_script)], input=payload, timeout=90)
        (directory / "pair-qr.png").write_bytes(qr)
    except (OSError, subprocess.SubprocessError):
        print("QR image is unavailable. Use the six-digit code.", flush=True)


def pairing_page(directory, folder, short_code, link):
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
<p>Sharing <b>{html.escape(folder)}</b>. Keep Aura Share running while you watch.</p>
<details><summary>Other ways to pair</summary>
<p><a href="pair-qr.html" target="_blank">Open pairing QR code</a>. It may take a moment to generate.</p>
<p>Or copy this link into the pairing field on Aura.</p>
<textarea readonly rows="3" aria-label="Pairing link">{html.escape(link)}</textarea></details>
<p>The code lasts 10 minutes and pairs one Aura.</p></html>""", encoding="utf-8")
    return page


def paired_page(directory, folder):
    page = directory / "pair.html"
    page.write_text(f"""<!doctype html><html lang="en"><meta charset="utf-8">
<title>Aura Share</title><meta name="viewport" content="width=device-width, initial-scale=1">
<style>html{{color-scheme:dark}}body{{margin:3rem auto;padding:0 1.25rem;max-width:38rem;font:18px system-ui}}</style>
<h1>Aura Share is running</h1><p>Sharing <b>{html.escape(folder)}</b> with your paired Aura.</p>
<p>Open <b>Mac media</b> on Aura. Leave the Terminal window open while you watch.</p></html>""", encoding="utf-8")
    return page


def prepare_pairing(directory, server, host, fingerprint):
    if server.paired_token_hash:
        return paired_page(directory, server.folder), None
    code, _ = server.offer.popitem()
    port = server.server_port
    link = "aura-media://pair?" + urlencode({"v": "1", "host": host, "port": port, "pin": fingerprint, "code": code})
    packet = b"\x01" + socket.inet_aton(host) + port.to_bytes(2, "big") + bytes.fromhex(fingerprint) + base64.urlsafe_b64decode(code)
    short_code = f"{secrets.randbelow(1_000_000):06d}"
    page = pairing_page(directory, server.folder, short_code, link)
    expires = time.monotonic() + PAIR_WINDOW
    server.offer[code] = expires
    server.code_pairing = CodePairing(short_code, fingerprint, expires)
    return page, base64.urlsafe_b64encode(packet)


def run_share(args, state, folder_listener):
    folder = args.folder or (None if args.choose_folder else state.folder)
    if folder is None or (not args.folder and not Path(folder).is_dir()):
        folder = choose_folder()
    if folder is None:
        return
    root = resolve_folder(folder)
    host = private_ipv4(args.host) if args.host else detect_host()
    key = state.identity()
    partner = None if args.reset_pairing else state.partner
    requested_port = state.port if args.port is None else args.port

    def save_partner(token_hash):
        state.save(root, server.server_port, token_hash)

    with tempfile.TemporaryDirectory(prefix="aura-share-") as temp:
        directory = Path(temp)
        pem, key, fingerprint = certificate(directory, host, key)
        try:
            server = Share((host, requested_port), root, partner, save_partner, folder_listener)
        except OSError as error:
            if args.port is not None or error.errno != errno.EADDRINUSE:
                raise
            server = Share((host, 0), root, partner, save_partner, folder_listener)
        with server:
            server.tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            server.tls.minimum_version = ssl.TLSVersion.TLSv1_2
            server.tls.load_cert_chain(pem, key)
            save_partner(partner)
            page, qr_payload = prepare_pairing(directory, server, host, fingerprint)
            try:
                unregister = advertise(host, server.server_port, fingerprint)
            except OSError as error:
                unregister = None
                print(f"{error}. Automatic Mac discovery is unavailable.", flush=True)
            print(f"Sharing {root.name} at {host}:{server.server_port}", flush=True)
            print(f"Pairing page: {page}", flush=True)
            print("Press Control-C to stop sharing.", flush=True)
            try:
                if not args.no_browser:
                    webbrowser.open(page.as_uri())
                if qr_payload:
                    threading.Thread(target=write_qr, args=(directory, qr_payload), daemon=True).start()
                server.serve_forever()
            except KeyboardInterrupt:
                pass
            finally:
                if unregister is not None:
                    unregister()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    folders = parser.add_mutually_exclusive_group()
    folders.add_argument("folder", nargs="?", help="Folder to share. Defaults to the last shared folder.")
    folders.add_argument("--choose-folder", action="store_true", help="Choose a different folder in Finder.")
    parser.add_argument("--reset-pairing", action="store_true", help="Revoke the old pairing and show a new code.")
    parser.add_argument("--host", help="Private IPv4 address assigned to this Mac")
    parser.add_argument("--port", type=int, help="Listening port. Defaults to the previous port when available.")
    parser.add_argument("--state-dir", type=Path, default=DEFAULT_DIRECTORY, help="Use a different share settings directory.")
    parser.add_argument("--no-browser", action="store_true", help="Print the pairing page path without opening it.")
    args = parser.parse_args()
    with exclusive_state(args.state_dir.expanduser()) as state:
        with listen_for_folders(state.directory) as listener:
            while True:
                try:
                    run_share(args, state, listener)
                    return
                except FolderChange as change:
                    args.folder = str(change.folder)
                    args.choose_folder = False
                    args.reset_pairing = False
                    # Rediscovery brings Aura to the new folder even if its browser is already open.
                    args.port = 0


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        raise SystemExit(f"Aura Share could not start: {error}")
