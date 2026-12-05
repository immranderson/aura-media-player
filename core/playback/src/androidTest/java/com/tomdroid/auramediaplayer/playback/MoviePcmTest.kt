package com.tomdroid.auramediaplayer.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MoviePcmTest {
    @Test
    fun movieSinkExposesAllSixChannelsAndInvalidatesBufferedAudioAfterSeek() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("surround", ".wav", context.cacheDir)
        try {
            writeSixChannelClip(source)
            withContext(Dispatchers.Main) {
                val output = DecodedAudio()
                val queue = Channel<PcmBlock>(16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
                output.input.value = queue
                val player = LocalPlayerFactory(context).video(output)
                try {
                    player.volume = 0f
                    player.setMediaItem(MediaItem.fromUri(Uri.fromFile(source)))
                    player.prepare()
                    player.play()
                    val first = withTimeout(8000L) { queue.receive() }
                    assertEquals(6, first.channels)
                    assertEquals(listOf(500, 1000, 1500, 2000, 2500, 3000),
                        (0 until first.channels).map { first.sample(0, it).toInt() })

                    val beforeSeek = output.epoch.value
                    player.seekTo(2100L)
                    val afterSeek = withTimeout(8000L) {
                        var block = queue.receive()
                        while (block.epoch == beforeSeek || block.positionMs < 2050L) block = queue.receive()
                        block
                    }
                    assertEquals(6, afterSeek.channels)
                    assertTrue(afterSeek.positionMs in 2050L..3500L)
                } finally {
                    player.release()
                    queue.cancel()
                }
            }
        } finally {
            source.delete()
        }
    }

    private fun writeSixChannelClip(file: File) {
        val channels = 6
        val rate = 48000
        val frames = rate * 4
        val frameBytes = channels * 2
        val dataBytes = frames * frameBytes
        val buffer = ByteBuffer.allocate(68 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(60 + dataBytes).put("WAVEfmt ".toByteArray()).putInt(40)
        buffer.putShort(0xfffe.toShort()).putShort(channels.toShort()).putInt(rate).putInt(rate * frameBytes)
        buffer.putShort(frameBytes.toShort()).putShort(16).putShort(22).putShort(16).putInt(0x3f)
        buffer.put(byteArrayOf(1, 0, 0, 0, 0, 0, 16, 0, -128, 0, 0, -86, 0, 56, -101, 113))
        buffer.put("data".toByteArray()).putInt(dataBytes)
        repeat(frames) {
            repeat(channels) { channel -> buffer.putShort(((channel + 1) * 500).toShort()) }
        }
        file.writeBytes(buffer.array())
    }
}
