from hashlib import sha256
from http.client import HTTPConnection
from pathlib import Path
from socketserver import TCPServer
from urllib.parse import urlencode
import json
import tempfile
import threading
import time
import unittest

from share import Share, certificate, prepare_pairing
from share_control import listen_for_folders, menu_request, running_pairing_page, update_running_share
from share_state import exclusive_state


class LoopbackShare(Share):
    finish_request = TCPServer.finish_request


class ShareStateTest(unittest.TestCase):
    def test_reopens_saved_folders_and_pairing_with_same_identity_on_another_address(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp).resolve()
            settings = directory / 'state'
            folder = directory / 'Movies'
            folder.mkdir()
            token_hash = 'd5' * 32
            with exclusive_state(settings) as first:
                _, _, first_pin = certificate(directory, '192.168.1.20', first.identity())
                roots = first.add(folder)
                first.save(roots, 8142, (token_hash,))
            with exclusive_state(settings) as reopened:
                self.assertEqual((reopened.folders, reopened.port, reopened.partners), (roots, 8142, (token_hash,)))
                _, _, second_pin = certificate(directory, '192.168.1.90', reopened.identity())
                self.assertEqual(first_pin, second_pin)
                self.assertEqual(reopened.key.stat().st_mode & 0o777, 0o600)
                self.assertEqual(reopened.config.stat().st_mode & 0o777, 0o600)

    def test_missing_key_invalidates_a_saved_pairing(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp).resolve()
            with exclusive_state(directory) as state:
                state.save(state.add(directory), 8142, ('d5' * 32,))
            with exclusive_state(directory) as state:
                state.identity()
                self.assertEqual(state.partners, ())
            with exclusive_state(directory) as state:
                self.assertEqual(state.partners, ())

    def test_migrates_the_legacy_folder_and_preserves_its_identity_after_removal(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp).resolve()
            folder = directory / 'old'
            settings = directory / 'state'
            settings.mkdir()
            (settings / 'share.json').write_text(json.dumps({
                'folder': str(folder), 'port': 8142, 'paired_token_hash': 'd5' * 32,
            }))
            with exclusive_state(settings) as state:
                self.assertEqual(state.folders[0].path, folder)
                old_id = state.legacy_id
                new = state.add(directory / 'new')[1:]
                state.save(new, state.port, state.partners)
            with exclusive_state(settings) as state:
                self.assertEqual(state.folders, new)
                self.assertEqual(state.legacy_id, old_id)
                self.assertEqual(state.partners, ('d5' * 32,))

    def test_live_add_and_remove_keep_pairing_and_isolate_same_named_files(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp).resolve()
            first = directory / 'one' / 'Movies'
            second = directory / 'two' / 'Movies'
            first.mkdir(parents=True)
            second.mkdir(parents=True)
            (first / 'clip.mp4').write_bytes(b'first')
            (second / 'clip.mp4').write_bytes(b'second')
            (second / 'Soundtracks').mkdir()
            (second / 'Soundtracks' / 'A & B.mp3').write_bytes(b'music')
            (second / 'outside.mp4').symlink_to(first / 'clip.mp4')
            settings = directory / 'state'
            token = 'paired-client'
            token_hash = sha256(token.encode()).hexdigest()
            with exclusive_state(settings) as state, listen_for_folders(settings) as listener:
                roots = state.add(first)
                with LoopbackShare(('127.0.0.1', 0), state, roots, (token_hash,), listener) as server:
                    state.save(roots, server.server_port, (token_hash,))
                    worker = threading.Thread(target=server.serve_forever, kwargs={'poll_interval': .02})
                    worker.start()
                    try:
                        def fetch(path, authorized=True, **headers):
                            if authorized:
                                headers['Authorization'] = 'Bearer ' + token
                            connection = HTTPConnection('127.0.0.1', server.server_port, timeout=2)
                            try:
                                connection.request('GET', path, headers=headers)
                                response = connection.getresponse()
                                return response.status, response.read()
                            finally:
                                connection.close()

                        self.assertEqual(fetch('/v1/shares', authorized=False)[0], 401)
                        self.assertTrue(update_running_share(settings, second))
                        self.assertTrue(update_running_share(settings, second))
                        items = json.loads(fetch('/v1/shares')[1])['items']
                        self.assertEqual([item['name'] for item in items], ['Movies', 'Movies (2)'])
                        second_id = items[1]['id']
                        listing = json.loads(fetch('/v1/list?share=' + second_id)[1])['items']
                        self.assertEqual(next(item['bytes'] for item in listing if item['name'] == 'clip.mp4'), 6)
                        self.assertEqual(fetch('/v1/media?path=clip.mp4'), (200, b'first'))
                        self.assertEqual(fetch(f'/v1/media?path=clip.mp4&share={second_id}', Range='bytes=1-3'), (206, b'eco'))
                        connection = HTTPConnection('127.0.0.1', server.server_port, timeout=2)
                        try:
                            url = f'/v1/media?path=clip.mp4&share={second_id}'
                            connection.request('HEAD', url, headers={'Authorization': 'Bearer ' + token})
                            response = connection.getresponse()
                            tag = response.getheader('ETag')
                            self.assertTrue(tag.startswith('"') and tag.endswith('"'))
                            response.read()
                            self.assertEqual(fetch(url, Range='bytes=3-', **{'If-Range': tag}), (206, b'ond'))
                            (second / 'clip.mp4').write_bytes(b'edited')
                            self.assertEqual(fetch(url, Range='bytes=3-', **{'If-Range': tag}), (200, b'edited'))
                            (second / 'clip.mp4').write_bytes(b'second')
                        finally:
                            connection.close()
                        nested = urlencode({'path': 'Soundtracks/A & B.mp3', 'share': second_id})
                        self.assertEqual(fetch('/v1/media?' + nested), (200, b'music'))
                        self.assertEqual(fetch(f'/v1/media?path=outside.mp4&share={second_id}')[0], 404)
                        self.assertEqual(fetch(f'/v1/media?path=../clip.mp4&share={second_id}')[0], 404)
                        self.assertTrue(update_running_share(settings, first, remove=True))
                        self.assertEqual(fetch('/v1/media?path=clip.mp4')[0], 404)
                        self.assertEqual(fetch(f'/v1/media?path=clip.mp4&share={second_id}'), (200, b'second'))
                    finally:
                        server.shutdown()
                        worker.join()
            with exclusive_state(settings) as state:
                self.assertEqual(state.partners, (token_hash,))
                self.assertEqual([(root.id, root.path) for root in state.folders], [(second_id, second)])


    def test_new_offer_recovers_unpaired_aura_and_keeps_the_old_device(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp).resolve()
            settings = directory / 'state'
            settings.mkdir()
            movies = directory / 'Movies'
            movies.mkdir()
            old_token = 'legacy-token'
            old_hash = sha256(old_token.encode()).hexdigest()
            (settings / 'share.json').write_text(json.dumps({
                'folder': str(movies), 'paired_token_hash': old_hash,
            }))
            with exclusive_state(settings) as state, listen_for_folders(settings) as listener:
                folders = state.folders
                with LoopbackShare(('127.0.0.1', 0), state, folders, state.partners, listener) as server:
                    server.show_pairing = lambda current: prepare_pairing(
                        directory, server.server_port, '192.168.1.20', 'a1' * 32, current, generate_qr=False,
                    )
                    worker = threading.Thread(target=server.serve_forever, kwargs={'poll_interval': .02})
                    worker.start()
                    try:
                        def request(method, path, token=None, code=None):
                            headers = {'Authorization': 'Bearer ' + token} if token else {}
                            body = json.dumps({'code': code}) if code is not None else None
                            connection = HTTPConnection('127.0.0.1', server.server_port, timeout=2)
                            try:
                                connection.request(method, path, body=body, headers=headers)
                                response = connection.getresponse()
                                return response.status, json.loads(response.read())
                            finally:
                                connection.close()

                        initial = json.loads(menu_request(settings, 'STATUS'))
                        self.assertTrue(initial['running'])
                        self.assertIsNone(initial['lastContact'])
                        self.assertEqual(initial['trustedDevices'], 1)
                        self.assertEqual(request('GET', '/v1/shares')[0], 401)
                        self.assertEqual(request('POST', '/v1/pair', code='unrequested')[0], 403)
                        self.assertIsNone(server.offer)
                        page = running_pairing_page(settings)
                        self.assertEqual(running_pairing_page(settings), page)
                        expired = server.offer.qr_code.decode('ascii')
                        server.offer.code_pairing.expires = time.monotonic() - 1
                        self.assertNotEqual(running_pairing_page(settings), page)
                        self.assertEqual(request('POST', '/v1/pair', code=expired)[0], 403)

                        active = server.offer
                        details = json.loads(menu_request(settings, 'PAIR_DETAILS'))
                        self.assertEqual(details['id'], active.identifier)
                        self.assertRegex(details['code'], r'^[0-9]{6}$')
                        self.assertEqual(len(details['qrPayload']), 84)
                        code = active.qr_code.decode('ascii')
                        status, response = request('POST', '/v1/pair', code=code)
                        self.assertEqual(status, 200)
                        new_token = response['token']
                        self.assertNotEqual(new_token, old_token)
                        connected = json.loads(menu_request(settings, 'STATUS'))
                        self.assertEqual(connected['lastPairedOffer'], details['id'])
                        self.assertIsNotNone(connected['lastContact'])
                        self.assertEqual(connected['trustedDevices'], 2)
                        self.assertEqual(request('POST', '/v1/pair', code=code)[0], 403)
                        self.assertNotEqual(running_pairing_page(settings), active.page)
                        for token in (old_token, new_token):
                            status, response = request('GET', '/v1/shares', token=token)
                            self.assertEqual(status, 200)
                            self.assertEqual(response['items'], [
                                {'id': folders[0].id, 'name': 'Movies', 'kind': 'folder'},
                            ])
                    finally:
                        server.shutdown()
                        worker.join()
            with exclusive_state(settings) as state:
                self.assertEqual(state.folders, folders)
                self.assertEqual(state.partners, (old_hash, sha256(new_token.encode()).hexdigest()))


if __name__ == '__main__':
    unittest.main()
