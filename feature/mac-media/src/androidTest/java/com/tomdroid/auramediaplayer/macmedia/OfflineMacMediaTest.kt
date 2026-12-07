package com.tomdroid.auramediaplayer.macmedia

import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class OfflineMacMediaTest {
    @Test fun resumesInterruptedHttpAtExactByteAndPlaysWithoutMac() = checkTransfer(replaced = false)

    @Test fun replacesPartialWhenTheMacFileChanges() = checkTransfer(replaced = true)

    private fun checkTransfer(replaced: Boolean) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val mac = MacMediaRepository(context)
        val movie = SavedMovie("aura-mac://test/.share/fixture/${UUID.randomUUID()}", "Episode 10")
        val bytes = ByteArray(1024 * 96) { (it % 251).toByte() }
        val interruptedAt = 30017
        val finalBytes = if (replaced) bytes.reversedArray() else bytes
        val first = OfflineMacMedia(context, mac)
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 6000
            val requests = async(Dispatchers.IO) {
                List(2) { attempt ->
                    server.accept().use { socket ->
                        socket.soTimeout = 6000
                        val reader = socket.getInputStream().bufferedReader()
                        reader.readLine()
                        val headers = generateSequence { reader.readLine()?.takeIf(String::isNotEmpty) }
                            .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
                        val resumed = attempt == 1 && !replaced
                        val offset = if (resumed) interruptedAt else 0
                        val header = buildString {
                            append(if (resumed) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK")
                            append("\r\nContent-Length: ${bytes.size-offset}\r\nConnection: close\r\n")
                            append("ETag: " + if (attempt == 1 && replaced) "\"updated\"" else "\"original\"")
                            if (resumed) append("\r\nContent-Range: bytes $offset-${bytes.lastIndex}/${bytes.size}")
                            append("\r\n\r\n")
                        }
                        val output = socket.getOutputStream()
                        output.write(header.toByteArray())
                        if (attempt == 0) output.write(bytes, 0, interruptedAt)
                        else output.write(finalBytes, offset, finalBytes.size-offset)
                        output.flush()
                        headers
                    }
                }
            }
            val open: (Uri) -> HttpURLConnection = {
                (URL("http://127.0.0.1:${server.localPort}/episode").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 2500
                    readTimeout = 2500
                }
            }
            try {
                try { first.download(movie, open) { _, _ -> }; fail("Expected incomplete transfer") }
                catch (_: IOException) {}
                assertNull(first.local(Uri.parse(movie.uri)))
                val restarted = OfflineMacMedia(context, mac)
                assertEquals(interruptedAt.toLong(), restarted.copied(movie))
                val progress = mutableListOf<Long>()
                restarted.download(movie, open) { count, _ -> progress.add(count) }
                assertEquals(if (replaced) 0L else interruptedAt.toLong(), progress.first())
                val headers = requests.await()
                assertNull(headers.first()["range"])
                assertEquals("bytes=$interruptedAt-", headers.last()["range"])
                assertEquals("\"original\"", headers.last()["if-range"])
                val uri = Uri.parse(movie.uri)
                assertArrayEquals(finalBytes, checkNotNull(restarted.local(uri)).readBytes())
                val source = checkNotNull(MacMediaSourceModule.resolver(mac, restarted).create(uri))
                try {
                    source.open(DataSpec.Builder().setUri(uri).setPosition(2000).setLength(256).build())
                    val buffer = ByteArray(256)
                    assertEquals(256, source.read(buffer, 0, buffer.size))
                    assertArrayEquals(finalBytes.copyOfRange(2000,2256), buffer)
                } finally { source.close() }
            } finally { first.remove(movie) }
        }
    }
}
