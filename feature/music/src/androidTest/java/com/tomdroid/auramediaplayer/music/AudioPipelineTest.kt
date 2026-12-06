package com.tomdroid.auramediaplayer.music

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Path
import android.graphics.RenderNode
import android.media.ImageReader
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tomdroid.auramediaplayer.playback.LocalPlayerFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.toList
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
        val painter = SpacePainter(context)
        val render = RenderNode("music shader check")
        val canvas = render.beginRecording(320, 160)
        try {
            for (scene in listOf(ListeningScene.RESONANCE, ListeningScene.HELIX, ListeningScene.COMET,
                ListeningScene.CIRCUIT, ListeningScene.STEPS, ListeningScene.PRISM, ListeningScene.CAMP, ListeningScene.AURORA)) {
                val audio = AudioFrame(Levels(.4f, .2f, .1f, .5f), FloatArray(WAVEFORM_POINTS),
                    ChannelSpectrum(Bands.of { .25f }, Bands.of { .15f }))
                val cue = RhythmCue(150, 1, .7f, -.1f)
                val chart = RhythmFrame(listOf(cue), .1f, .2f, listOf(cue))
                painter.draw(canvas, 950, audio, true, scene, rhythm = chart)
                painter.draw(canvas, 980, audio, false, scene, rhythm = chart)
            }
        } finally {
            render.endRecording()
        }
        TerrariumVolumePainter(context, globe = false)
        TerrariumVolumePainter(context, globe = true)
    }

    @Test fun rearSeamSplitsTheStrokeAtBothTextureEdges() {
        val bitmap = Bitmap.createBitmap(320, 160, Bitmap.Config.ARGB_8888)
        try {
            val path = Path()
            val projection = VisualProjection()
            projection.configure(320, 160, true, 1f)
            projection.start()
            projection.line(path, .3f, 0f, -1f)
            projection.line(path, -.3f, 0f, -1f)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 4f
            }
            Canvas(bitmap).drawPath(path, paint)
            assertTrue(Color.alpha(bitmap.getPixel(1, 80)) > 240)
            assertEquals(0, Color.alpha(bitmap.getPixel(160, 80)))
            assertTrue(Color.alpha(bitmap.getPixel(318, 80)) > 240)
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun theAudioWaveChangesTheTunnelSurfaceWhileTheVanishingPointStaysFixed() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val size = 320
        val frame = AudioFrame(Levels(.8f, .4f, .3f, .7f), FloatArray(WAVEFORM_POINTS),
            amplitude = WaveAmplitude(.98f, .65f))
        val profile = AudioWave.from((0L..2600L step 20L).map { TimedAudioFrame(it, frame) }, 0L)
        val chart = RhythmFrame(emptyList(), 0f, .8f, wave = profile)
        ImageReader.newInstance(size * 2, size, PixelFormat.RGBA_8888, 2).use { target ->
            val root = RenderNode("tunnel response check").apply { setPosition(0, 0, size * 2, size) }
            val renderer = HardwareRenderer()
            val painter = SpacePainter(context)
            try {
                renderer.setSurface(target.surface)
                renderer.setContentRoot(root)
                suspend fun render(
                    audio: AudioFrame,
                    rhythm: RhythmFrame,
                    scene: ListeningScene = ListeningScene.HELIX,
                    time: Long = 1800L,
                ): IntArray {
                    val canvas = root.beginRecording()
                    try {
                        painter.draw(canvas, time, audio, true, scene, rhythm = rhythm)
                    } finally {
                        root.endRecording()
                    }
                    renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
                    val image = withTimeoutOrNull(2500) {
                        var ready = target.acquireNextImage()
                        while (ready == null) {
                            delay(10)
                            ready = target.acquireNextImage()
                        }
                        ready
                    } ?: error("The hardware renderer did not produce a tunnel frame")
                    image.use {
                        val plane = it.planes.first()
                        val bytes = plane.buffer
                        return IntArray(size * 2 * size) { index ->
                            val offset = (index / (size * 2)) * plane.rowStride + (index % (size * 2)) * plane.pixelStride
                            Color.rgb(bytes.get(offset).toInt() and 255, bytes.get(offset + 1).toInt() and 255,
                                bytes.get(offset + 2).toInt() and 255)
                        }
                    }
                }
                val quiet = render(AudioFrame.Quiet, RhythmFrame.Quiet)
                val loud = render(frame, chart)
                val moved = quiet.indices.count { index ->
                    val change = kotlin.math.abs(Color.blue(quiet[index]) - Color.blue(loud[index])) +
                        kotlin.math.abs(Color.green(quiet[index]) - Color.green(loud[index]))
                    change > 42
                }
                assertTrue("changed waveform pixels: $moved", moved > 850)
                val center = size * size + size
                assertEquals(quiet[center], loud[center])
                val quietLater = render(AudioFrame.Quiet, RhythmFrame.Quiet, time = 2030L)
                val loudLater = render(frame, chart, time = 2030L)
                val animated = loud.indices.count { i ->
                    val before = Color.blue(loud[i]) - Color.blue(quiet[i])
                    val after = Color.blue(loudLater[i]) - Color.blue(quietLater[i])
                    kotlin.math.abs(after - before) > 25
                }
                assertTrue("The same waveform snapshot should deform over time: $animated pixels", animated > 500)
                assertEquals(quietLater[center], loudLater[center])
                val transient = (0L..2600L step 20L).map { time ->
                    val peak = listOf(420L, 850L, 1290L, 1860L, 2350L).maxOf { beat ->
                        (1f - kotlin.math.abs(beat - time) / 190f).coerceIn(0f, 1f)
                    }
                    TimedAudioFrame(time, AudioFrame(Levels.Quiet, FloatArray(WAVEFORM_POINTS),
                        amplitude = WaveAmplitude(peak, peak * .55f, peak, peak * .52f)))
                }
                val approaching = RhythmFrame.Quiet.copy(wave = AudioWave.from(transient, 120L))
                val closer = RhythmFrame.Quiet.copy(wave = AudioWave.from(transient, 420L))
                val firstWave = render(frame, approaching)
                val nextWave = render(frame, closer)
                assertEquals(firstWave[center], nextWave[center])
                assertTrue(firstWave.indices.count { firstWave[it] != nextWave[it] } > 1000)
                if (InstrumentationRegistry.getArguments().getString("captureTunnel") == "true") {
                    val prism = render(frame, closer, ListeningScene.PRISM)
                    for ((name, pixels) in listOf("helix" to nextWave, "prism" to prism)) {
                        val image = Bitmap.createBitmap(pixels, size * 2, size, Bitmap.Config.ARGB_8888)
                        try {
                            File(context.cacheDir, "surface-wave-$name.png").outputStream().use {
                                image.compress(Bitmap.CompressFormat.PNG, 100, it)
                            }
                        } finally {
                            image.recycle()
                        }
                    }
                }
            } finally {
                renderer.destroy()
            }
        }
        Unit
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

    @Test fun previewReadsTheSameHitSecondsEarlyAndAfterASeek() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("lookahead", ".wav", context.cacheDir)
        try {
            writeWave(file, 4) { frame, rate ->
                val time = frame.toFloat() / rate
                if (time in 2.32f..2.54f) 8000 * sin(2 * PI * 1200 * frame / rate) else 0.0
            }
            val preview = MusicLookahead(context, LocalPlayerFactory(context))
            for (start in listOf(0L, 1800L)) {
                val frames = withTimeoutOrNull(10000) {
                    preview.chunks(Uri.fromFile(file), start).toList().flatten()
                }.orEmpty()
                assertTrue("preview decoded across the hit after starting at $start: ${frames.size}", frames.isNotEmpty())
                assertTrue(frames.first().time >= start)
                assertTrue(frames.zipWithNext().all { (before, after) -> before.time < after.time })
                val early = rhythmFrame(frames, start, RhythmStyle.STEPS)
                val cue = early.cues.first { it.offsetMs + start in 2290L..2390L && it.lane == 1 }
                assertEquals(0f, early.impact, .001f)
                assertTrue(rhythmFrame(frames, start + cue.offsetMs, RhythmStyle.STEPS).impact > .2f)
            }
        } finally {
            file.delete()
        }
        Unit
    }

    private fun writeWave(file: File, seconds: Int, value: (Int, Int) -> Double) {
        val rate = 24000
        val bytes = rate * 2 * seconds
        val wave = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
        wave.put("RIFF".toByteArray()).putInt(bytes + 36).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(bytes)
        repeat(bytes / 2) { wave.putShort(value(it, rate).toInt().toShort()) }
        file.writeBytes(wave.array())
    }

    @Test fun localDecoderDrivesTheMeterAcrossASeekAndPlaylistTransition() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("tone", ".wav", context.cacheDir)
        try {
            writeWave(source, 3) { frame, rate -> 8000 * sin(2 * PI * 60 * frame / rate) }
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
