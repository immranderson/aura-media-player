package com.tomdroid.auramediaplayer.macmedia

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** SRP-6a using the RFC 5054 2048-bit group and SHA-256. */
internal class MacCodePairing(private val code: String, private val fingerprint: String) {
    private val privateKey = BigInteger(256, random).let { if (it.signum() == 0) BigInteger.ONE else it }
    private val clientKey = pad(generator.modPow(privateKey, prime))
    val publicKey = clientKey.toHexString()

    init { require(code.length == 6 && code.all { it in '0'..'9' }) }

    fun proofs(saltHex: String, challengeHex: String, serverKeyHex: String): Proofs {
        val salt = saltHex.fixedHex(16)
        val challenge = challengeHex.fixedHex(16)
        val serverKey = serverKeyHex.fixedHex(256)
        val publicServer = number(serverKey)
        require(publicServer.signum() > 0 && publicServer < prime)
        val keys = clientKey + serverKey
        val scramble = number(hash(keys))
        require(scramble.signum() > 0)
        val exponent = number(hash(salt + hash("aura:$code".encodeToByteArray())))
        val base = (publicServer - multiplier * generator.modPow(exponent, prime)).mod(prime)
        require(base.signum() > 0)
        val secret = base.modPow(privateKey + scramble * exponent, prime)
        val key = hash(pad(secret))
        val transcript = "aura-code-v1".encodeToByteArray() + fingerprint.fixedHex(32) + challenge + salt + keys
        val client = hmac(key, "client".encodeToByteArray() + transcript)
        val server = hmac(key, "server".encodeToByteArray() + transcript)
        return Proofs(client.toHexString(), server)
    }

    internal class Proofs(val client: String, private val server: ByteArray) {
        fun authenticates(proof: String): Boolean = runCatching {
            MessageDigest.isEqual(server, proof.fixedHex(32))
        }.getOrDefault(false)
    }

    private companion object {
        val random = SecureRandom()
        val prime = BigInteger("""
            AC6BDB41324A9A9BF166DE5E1389582FAF72B6651987EE07FC3192943DB56050
            A37329CBB4A099ED8193E0757767A13DD52312AB4B03310DCD7F48A9DA04FD50
            E8083969EDB767B0CF6095179A163AB3661A05FBD5FAAAE82918A9962F0B93B8
            55F97993EC975EEAA80D740ADBF4FF747359D041D5C33EA71D281E446B14773B
            CA97B43A23FB801676BD207A436C6481F1D2B9078717461A5B9D32E688F87748
            544523B524B0D57D5EA77A2775D2ECFA032CFBDBF52FB3786160279004E57AE6
            AF874E7303CE53299CCC041C7BC308D82A5698F3A8D0C38271AE35F8E9DBFBB6
            94B5C803D89F7AE435DE236D525F54759B65E372FCD68EF20FA7111F9E4AFF73
        """.trimIndent().replace("\n", ""), 16)
        val generator = BigInteger.TWO
        val multiplier = number(hash(pad(prime) + pad(generator)))

        fun hash(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
        fun number(bytes: ByteArray) = BigInteger(1, bytes)
        fun pad(number: BigInteger): ByteArray = number.toString(16).padStart(512, '0').hexToByteArray()
        fun String.fixedHex(bytes: Int): ByteArray {
            require(length == bytes * 2)
            return hexToByteArray()
        }
        fun hmac(key: ByteArray, bytes: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(bytes)
        }
    }
}
