import hmac
import time
import unittest

from code_pairing import CodePairing, G, MULTIPLIER, N, digest, pad


class CodePairingTest(unittest.TestCase):
    code = '014572'
    pin = 'a1' * 32
    private = 0x5BADF00DCAFE

    def new_pairing(self, seconds=600):
        return CodePairing(self.code, self.pin, time.monotonic() + seconds)

    def start(self, pairing):
        return pairing.start(pad(pow(G, self.private, N)).hex())

    def proofs(self, reply, code=None, pin=None):
        public = pad(pow(G, self.private, N))
        server = bytes.fromhex(reply['publicKey'])
        salt = bytes.fromhex(reply['salt'])
        challenge = bytes.fromhex(reply['challenge'])
        exponent = int.from_bytes(digest(salt + digest(f'aura:{code or self.code}'.encode())), 'big')
        scramble = int.from_bytes(digest(public + server), 'big')
        base = (int.from_bytes(server, 'big') - MULTIPLIER * pow(G, exponent, N)) % N
        key = digest(pad(pow(base, self.private + scramble * exponent, N)))
        transcript = b'aura-code-v1' + bytes.fromhex(pin or self.pin) + challenge + salt + public + server
        return tuple(hmac.digest(key, role + transcript, 'sha256').hex() for role in (b'client', b'server'))

    def test_mutual_proof_and_single_use_challenge(self):
        pairing = self.new_pairing()
        reply = self.start(pairing)
        client, server = self.proofs(reply)
        self.assertEqual(pairing.finish(reply['challenge'], client), server)
        self.assertIsNone(pairing.finish(reply['challenge'], client))

    def test_wrong_code_and_wrong_certificate_fail(self):
        pairing = self.new_pairing()
        for mismatch in ({'code': '014573'}, {'pin': 'af' * 32}):
            reply = self.start(pairing)
            wrong_proof, _ = self.proofs(reply, **mismatch)
            self.assertIsNone(pairing.finish(reply['challenge'], wrong_proof))

    def test_expiration_attempt_limit_and_zero_public_key(self):
        self.assertIsNone(self.start(self.new_pairing(seconds=-1)))
        pairing = self.new_pairing()
        with self.assertRaises(ValueError):
            pairing.start('0' * 512)
        for _ in range(8):
            reply = self.start(pairing)
            self.assertIsNone(pairing.finish(reply['challenge'], '0' * 64))
        self.assertIsNone(self.start(pairing))


if __name__ == '__main__':
    unittest.main()
