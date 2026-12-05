"""SRP-6a short-code authentication for one Aura Share session."""

import hashlib
import hmac
import re
import secrets
import time

# RFC 5054 Appendix A, 2048-bit group. The exchange and its proofs use SHA-256.
N = int('''AC6BDB41324A9A9BF166DE5E1389582FAF72B6651987EE07FC3192943DB56050
A37329CBB4A099ED8193E0757767A13DD52312AB4B03310DCD7F48A9DA04FD50
E8083969EDB767B0CF6095179A163AB3661A05FBD5FAAAE82918A9962F0B93B8
55F97993EC975EEAA80D740ADBF4FF747359D041D5C33EA71D281E446B14773B
CA97B43A23FB801676BD207A436C6481F1D2B9078717461A5B9D32E688F87748
544523B524B0D57D5EA77A2775D2ECFA032CFBDBF52FB3786160279004E57AE6
AF874E7303CE53299CCC041C7BC308D82A5698F3A8D0C38271AE35F8E9DBFBB6
94B5C803D89F7AE435DE236D525F54759B65E372FCD68EF20FA7111F9E4AFF73'''.replace('\n', ''), 16)
G = 2


def pad(number):
    return number.to_bytes(256, 'big')


def digest(data):
    return hashlib.sha256(data).digest()


MULTIPLIER = int.from_bytes(digest(pad(N) + pad(G)), 'big')


class CodePairing:
    """The caller serializes these operations with the other pairing methods."""

    def __init__(self, code, fingerprint, expires):
        self.salt = secrets.token_bytes(16)
        exponent = int.from_bytes(digest(self.salt + digest(b'aura:' + code.encode('ascii'))), 'big')
        self.verifier = pow(G, exponent, N)
        self.fingerprint = bytes.fromhex(fingerprint)
        self.expires = expires
        self.attempts = 8
        self.challenges = {}

    def start(self, public_key):
        if not isinstance(public_key, str) or not re.fullmatch(r'[0-9a-f]{512}', public_key):
            raise ValueError('Invalid SRP public key')
        client_key = int(public_key, 16)
        if not 0 < client_key < N:
            raise ValueError('Invalid SRP public key')
        now = time.monotonic()
        if now >= self.expires or self.attempts == 0:
            return None
        self.challenges = {key: value for key, value in self.challenges.items() if value[0] > now}
        if len(self.challenges) >= 16:
            return None
        private_key = secrets.randbits(256) or 1
        server_key = (MULTIPLIER * self.verifier + pow(G, private_key, N)) % N
        public_keys = pad(client_key) + pad(server_key)
        scramble = int.from_bytes(digest(public_keys), 'big')
        secret = pow(client_key * pow(self.verifier, scramble, N) % N, private_key, N)
        challenge = secrets.token_bytes(16)
        transcript = b'aura-code-v1' + self.fingerprint + challenge + self.salt + public_keys
        key = digest(pad(secret))
        client = hmac.digest(key, b'client' + transcript, 'sha256')
        server = hmac.digest(key, b'server' + transcript, 'sha256')
        self.challenges[challenge.hex()] = (now + 30, client, server)
        return {'challenge': challenge.hex(), 'salt': self.salt.hex(), 'publicKey': pad(server_key).hex()}

    def finish(self, challenge, proof):
        if not isinstance(challenge, str) or not isinstance(proof, str):
            raise ValueError('Invalid SRP proof')
        pending = self.challenges.pop(challenge, None)
        now = time.monotonic()
        if not pending or now >= self.expires or pending[0] <= now or self.attempts == 0:
            return None
        self.attempts -= 1
        if not re.fullmatch(r'[0-9a-f]{64}', proof) or not hmac.compare_digest(pending[1], bytes.fromhex(proof)):
            return None
        return pending[2].hex()
