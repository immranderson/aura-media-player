package com.tomdroid.auramediaplayer.macmedia

import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class OfflineMacMediaTest {
    @Test fun interruptedCopiesStayHiddenAndCompletedCopiesSeekAfterRestart() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val mac = MacMediaRepository(context)
        val library = OfflineMacMedia(context, mac)
        val movie = SavedMovie("aura-mac://test/.share/fixture/${UUID.randomUUID()}", "Episode 10")
        val uri = Uri.parse(movie.uri)
        val bytes = ByteArray(4096) { (it % 251).toByte() }
        try {
            try {
                library.saveStream(movie, 8192, bytes.inputStream()) { _, _ -> }
                fail("A short transfer must be rejected")
            } catch (_: IOException) {}
            assertNull(library.local(uri))
            library.saveStream(movie, bytes.size.toLong(), bytes.inputStream()) { _, _ -> }
            val reopened = OfflineMacMedia(context, mac)
            assertTrue(movie in reopened.saved.value)
            val source = checkNotNull(MacMediaSourceModule.resolver(mac, reopened).create(uri))
            try {
                source.open(DataSpec.Builder().setUri(uri).setPosition(2000).setLength(256).build())
                val buffer = ByteArray(256)
                assertEquals(256, source.read(buffer, 0, buffer.size))
                assertArrayEquals(bytes.copyOfRange(2000,2256), buffer)
            } finally { source.close() }
        } finally { library.remove(movie) }
        assertNull(library.local(uri))
    }
}
