package com.tomdroid.auramediaplayer.music

import android.content.ContextWrapper
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tomdroid.auramediaplayer.playback.LocalPlayerFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class AudioPipelineTest {
    @Test fun musicShadersCompileOnTheDeviceGraphicsRuntime() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SpacePainter(context)
        TerrariumVolumePainter(context, globe = false)
        TerrariumVolumePainter(context, globe = true)
    }

    @Test fun savedRoomLayoutRestoresObjectPosesAndSpeakerRoutes() {
        val activityContext = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "layout-test-" + java.util.UUID.randomUUID()
        val context = object : ContextWrapper(activityContext) {
            override fun getSharedPreferences(ignored: String, mode: Int) = activityContext.getSharedPreferences(name, mode)
        }
        try {
            val pose = androidx.xr.runtime.math.Pose(androidx.xr.runtime.math.Vector3(.5f, .2f, -.3f))
            val layout = ListeningLayout("Stereo", listOf(Garden(9, GardenStyle.SPEAKER,
                com.tomdroid.auramediaplayer.spatialaudio.SpeakerRoute.RIGHT)), mapOf(9 to pose))
            ListeningLayoutRepository(context).save(listOf(layout))
            assertEquals(listOf(layout), ListeningLayoutRepository(context).load())
        } finally { activityContext.deleteSharedPreferences(name) }
    }

    @Test fun playlistsRestoreSelectedListAndOrderAcrossStoreInstances() {
        val activityContext = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "playlist-test-" + java.util.UUID.randomUUID()
        val context = object : ContextWrapper(activityContext) {
            override fun getSharedPreferences(ignored: String, mode: Int) = activityContext.getSharedPreferences(name, mode)
        }
        try {
            val song = Song("one", "content://music/17", "First song")
            val list = Playlist.create("Mix").copy(songs = listOf(song, song.copy(id = "two"))).move(0, 1)
            val lists = listOf(Playlist.create("Empty"), list)
            PlaylistStore(context).save(lists, list.id)
            val restored = PlaylistStore(context)
            assertEquals(lists, restored.read())
            assertEquals(list.id, restored.selected)
        } finally { activityContext.deleteSharedPreferences(name) }
    }

    @Test fun localDecoderDrivesTheMeterAcrossASeekAndPlaylistTransition() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("tone", ".wav", context.cacheDir)
        try {
            val rate = 24000
            val bytes = rate * 2 * 3
            val wave = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
            wave.put("RIFF".toByteArray()).putInt(bytes + 36).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(bytes)
            repeat(bytes / 2) { wave.putShort((8000 * sin(2 * PI * 60 * it / rate)).toInt().toShort()) }
            source.writeBytes(wave.array())
            withContext(Dispatchers.Main) {
                val spectrum = MusicSpectrum()
                val decodedTime = kotlinx.coroutines.flow.MutableStateFlow(-1L)
                val player = LocalPlayerFactory(context).music(spectrum) { timestamp ->
                    decodedTime.value = timestamp
                    spectrum.bufferStartsAt(timestamp)
                }
                try {
                    player.volume = 0f
                    val item = MediaItem.fromUri(Uri.fromFile(source))
                    player.setMediaItems(listOf(item, item))
                    player.prepare()
                    player.play()
                    suspend fun awaitBass(index: Int, stage: String) {
                        val reached = withTimeoutOrNull(10000) {
                            while (true) {
                                val frame = spectrum.frameAt(player.currentPosition)
                                val waveform = frame.copyWaveform()
                                if (player.currentMediaItemIndex == index && frame.levels.bass >= .25f &&
                                    waveform.any { it > .1f } && waveform.any { it < -.1f }) break
                                delay(20)
                            }
                            true
                        }
                        assertTrue("$stage: item=${player.currentMediaItemIndex}, position=${player.currentPosition}, " +
                            "decoded=${decodedTime.value}, bands=${spectrum.at(player.currentPosition)}, " +
                            "state=${player.playbackState}, playing=${player.isPlaying}, error=${player.playerError}", reached == true)
                    }
                    awaitBass(0, "first track")
                    player.seekTo(0, 1800)
                    awaitBass(0, "seek")
                    assertTrue(player.currentPosition >= 1800)
                    awaitBass(1, "second track")
                } finally { player.release() }
            }
        } finally { source.delete() }
        Unit
    }
}
