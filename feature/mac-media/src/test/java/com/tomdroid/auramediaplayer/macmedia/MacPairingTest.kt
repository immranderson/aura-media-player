package com.tomdroid.auramediaplayer.macmedia

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MacPairingTest {
    private val pin = "ab".repeat(32)
    private val code = "Z".repeat(32)
    private val link = "aura-media://pair?v=1&host=192.168.1.27&port=8142&pin=$pin&code=$code"

    @Test fun readsLocalQrPayload() {
        val offer = MacPairing(MacEndpoint("192.168.1.27", 8142, pin), code)
        assertEquals(offer, MacPairing.parseQr(link))
        // Version 1, IPv4 octets, a big-endian port, the certificate pin, and the pairing code.
        val compact = "AcCoARsfzqurq6urq6urq6urq6urq6urq6urq6urq6urq6urq6urZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZ"
        assertEquals(offer, MacPairing.parseQr(compact))
        assertThrows(IllegalArgumentException::class.java) { MacPairing.parseQr(compact.dropLast(1) + "=") }
    }

    @Test fun rejectsPublicHostsAndAmbiguousOffers() {
        val invalid = listOf(
            link.replace("192.168.1.27", "8.8.8.8"),
            link.replace("192.168.1.27", "192.168.01.27"),
            link.replace("192.168.1.27", "192.168.1.27.example.com"),
            link.replace("aura-media://pair", "aura-media://other@pair"),
            link.replace("port=8142", "port=65536"),
            "$link&host=10.0.0.1",
            "$link#extra",
        )
        for (offer in invalid) assertThrows(IllegalArgumentException::class.java) { MacPairing.parse(offer) }
    }
}
