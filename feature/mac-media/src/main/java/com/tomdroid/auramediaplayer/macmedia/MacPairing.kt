package com.tomdroid.auramediaplayer.macmedia

import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.util.Base64

internal data class MacEndpoint(val host: String, val port: Int, val pin: String) {
    init {
        require(isPrivateIpv4(host) && port in 1..65535 && pin.matches(Regex("[0-9a-f]{64}")))
    }
}

internal data class MacPairing(val endpoint: MacEndpoint, val code: String) {
    init { require(code.matches(Regex("[A-Za-z0-9_-]{32}"))) }

    companion object {
        fun parseQr(text: String): MacPairing {
            if (text.startsWith("aura-media:")) return parse(text)
            require(text.length == 84)
            val bytes = Base64.getUrlDecoder().decode(text)
            require(bytes.size == 63)
            val packet = ByteBuffer.wrap(bytes)
            require(packet.get().toInt() == 1)
            val host = List(4) { packet.get().toInt() and 0xff }.joinToString(".")
            val port = packet.short.toInt() and 0xffff
            val pin = ByteArray(32).also { packet.get(it) }.toHexString()
            val code = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(24).also { packet.get(it) })
            return MacPairing(MacEndpoint(host, port, pin), code)
        }

        fun parse(text: String): MacPairing {
            val cleaned = text.trim()
            require(cleaned.length <= 420)
            val link = URI(cleaned)
            require(link.scheme == "aura-media" && link.rawAuthority == "pair" &&
                link.rawPath.isEmpty() && link.rawFragment == null)
            val parts = link.rawQuery?.split('&') ?: throw IllegalArgumentException()
            val fields = parts.associate { part ->
                val separator = part.indexOf('=')
                require(separator > 0)
                part.substring(0, separator) to URLDecoder.decode(part.substring(separator + 1), "UTF-8")
            }
            require(parts.size == 5 && fields.keys == setOf("v", "host", "port", "pin", "code") && fields["v"] == "1")
            return MacPairing(
                MacEndpoint(fields.getValue("host"), fields.getValue("port").toInt(), fields.getValue("pin")),
                fields.getValue("code"),
            )
        }
    }
}

private fun isPrivateIpv4(host: String): Boolean {
    val octets = host.split('.')
    if (octets.size != 4) return false
    val numbers = octets.map { text ->
        val number = text.toIntOrNull() ?: return false
        if (number !in 0..255 || number.toString() != text) return false
        number
    }
    return numbers[0] == 10 || numbers[0] == 192 && numbers[1] == 168 ||
        numbers[0] == 172 && numbers[1] in 16..31
}
