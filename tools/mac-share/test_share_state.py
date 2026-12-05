from pathlib import Path
import tempfile
import unittest

from share import certificate
from share_state import exclusive_state


class ShareStateTest(unittest.TestCase):
    def test_reopens_last_folder_and_pairing_with_same_identity_on_another_address(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            settings = directory / 'state'
            folder = directory / 'Movies'
            folder.mkdir()
            token_hash = 'd5' * 32
            with exclusive_state(settings) as first:
                _, _, first_pin = certificate(directory, '192.168.1.20', first.identity())
                first.save(folder, 8142, token_hash)
            with exclusive_state(settings) as reopened:
                self.assertEqual((reopened.folder, reopened.port, reopened.partner), (folder, 8142, token_hash))
                _, _, second_pin = certificate(directory, '192.168.1.90', reopened.identity())
                self.assertEqual(first_pin, second_pin)
                self.assertEqual(reopened.key.stat().st_mode & 0o777, 0o600)
                self.assertEqual(reopened.config.stat().st_mode & 0o777, 0o600)

    def test_missing_key_invalidates_a_saved_pairing(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            with exclusive_state(directory) as state:
                state.save(directory, 8142, 'd5' * 32)
            with exclusive_state(directory) as state:
                state.identity()
                self.assertIsNone(state.partner)
            with exclusive_state(directory) as state:
                self.assertIsNone(state.partner)


if __name__ == '__main__':
    unittest.main()
