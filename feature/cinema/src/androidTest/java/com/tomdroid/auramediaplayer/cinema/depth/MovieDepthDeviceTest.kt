package com.tomdroid.auramediaplayer.cinema.depth

import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.media.ImageReader
import android.media.MediaPlayer
import android.os.SystemClock
import java.io.File
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tomdroid.auramediaplayer.cinema.DepthModel
import java.nio.ByteBuffer
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MovieDepthDeviceTest {
    @Test
    fun zipDepthProducesNonuniformDepthOnTheDevice() = assertModelProducesDepth(DepthModel.ZIP_DEPTH, "ZipDepth")

    @Test
    fun fastZipDepthProducesNonuniformDepthOnTheDevice() = assertModelProducesDepth(DepthModel.ZIP_DEPTH_FAST, "ZipDepth Fast")

    @Test
    fun midasProducesNonuniformDepthOnTheDevice() = assertModelProducesDepth(DepthModel.MIDAS, "MiDaS")

    private fun assertModelProducesDepth(choice: DepthModel, label: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        MovieDepthEstimator.open(context, choice).use { model ->
            assertEquals(label, model.name)
            val (width, height) = model.input
            val pixels = ByteBuffer.allocateDirect(width * height * 4)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val roadWidth = (height - y) / 2
                    val pillar = x in width / 8..width / 4 && y in height / 10..height * 4 / 5
                    val road = kotlin.math.abs(x - width / 2) < roadWidth && y < height / 2
                    val color = when {
                        pillar -> intArrayOf(178, 65, 30)
                        road -> intArrayOf(58, 65, 70)
                        y > height / 2 -> intArrayOf(110, 145, 191)
                        else -> intArrayOf(55, 102, 43)
                    }
                    color.forEach { pixels.put(it.toByte()) }
                    pixels.put(255.toByte())
                }
            }
            val depth = checkNotNull(model.estimate(pixels))
            assertEquals(DEPTH_SIZE * DEPTH_SIZE, depth.size)
            assertTrue("The model should distinguish more than a few depth levels", depth.toSet().size > 16)
        }
    }

    @Test
    fun aMovieFrameReachesThePackedStereoOutputSurface() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ImageReader.newInstance(256, 128, PixelFormat.RGBA_8888, 3).use { output ->
            coroutineScope {
                val renderer = StereoVideoBridge(context, this, output.surface, 256, 128)
                try {
                    val source = withTimeout(7000L) { renderer.start() }
                    val canvas = source.lockCanvas(null)
                    try {
                        canvas.drawColor(Color.BLUE)
                        val paint = Paint().apply { color = Color.RED }
                        canvas.drawRect(RectF(25f, 30f, 100f, 95f), paint)
                    } finally { source.unlockCanvasAndPost(canvas) }
                    withTimeout(6000L) { renderer.awaitFirstFrame() }
                    val image = withTimeout(2000L) {
                        var frame = output.acquireLatestImage()
                        while (frame == null) {
                            kotlinx.coroutines.delay(20)
                            frame = output.acquireLatestImage()
                        }
                        frame
                    }
                    image.use {
                        assertEquals(256, it.width)
                        assertEquals(128, it.height)
                        val plane = it.planes.single()
                        for (x in listOf(62, 190)) {
                            val pixel = 64 * plane.rowStride + x * plane.pixelStride
                            val red = plane.buffer.get(pixel).toInt() and 255
                            val blue = plane.buffer.get(pixel + 2).toInt() and 255
                            assertTrue("The source rectangle reaches both eye buffers", red > blue)
                        }
                    }
                    renderer.setPresentation(flat = true, paused = true)
                    val comparison = withTimeout(2000L) {
                        var frame = output.acquireLatestImage()
                        while (frame == null) {
                            kotlinx.coroutines.delay(20)
                            frame = output.acquireLatestImage()
                        }
                        frame
                    }
                    comparison.use {
                        val plane = it.planes.single()
                        for (x in listOf(20, 62, 100)) {
                            val pixel = 64 * plane.rowStride + x * plane.pixelStride
                            assertEquals(plane.buffer.getInt(pixel), plane.buffer.getInt(pixel + 128 * plane.pixelStride))
                        }
                    }
                } finally {
                    renderer.close()
                }
            }
        }
    }
    @Test
    fun convertedVideoKeepsSubmittingFramesAfterDepthInference() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val fixture = InstrumentationRegistry.getArguments().getString("depthClip")
        assumeTrue("Pass a local playback fixture to run the on-device cadence check", fixture != null)
        val file = File(instrumentation.targetContext.cacheDir, checkNotNull(fixture))
        assertTrue(file.isFile)
        ImageReader.newInstance(3840, 1080, PixelFormat.RGBA_8888, 4).use { output ->
            coroutineScope {
                val renderer = StereoVideoBridge(instrumentation.targetContext, this, output.surface, 3840, 1080)
                val player = MediaPlayer()
                var preview: kotlinx.coroutines.Job? = null
                try {
                    val surface = withTimeout(7000L) { renderer.start() }
                    player.setDataSource(file.absolutePath)
                    player.setSurface(surface)
                    player.setVolume(0f, 0f)
                    player.prepare()
                    player.start()
                    val enablePreview = InstrumentationRegistry.getArguments().getString("cutPreview") == "true"
                    var candidates = 0
                    if (enablePreview) preview = launch {
                        LocalCutPreview(instrumentation.targetContext, android.net.Uri.fromFile(file),
                            DepthModel.ZIP_DEPTH, 16f / 9f).use { worker ->
                            while (true) {
                                worker.next(player.currentPosition.toLong())?.let {
                                    candidates++
                                    renderer.offerPreview(it, player.currentPosition.toLong())
                                }
                                kotlinx.coroutines.delay(320)
                            }
                        }
                    }
                    val start = SystemClock.uptimeMillis()
                    var sampled = 0
                    while (SystemClock.uptimeMillis() - start < 17_000L) {
                        var image = output.acquireNextImage()
                        while (image != null) {
                            image.close()
                            if (SystemClock.uptimeMillis() - start > 3_000L) sampled++
                            image = output.acquireNextImage()
                        }
                        kotlinx.coroutines.delay(5)
                    }
                    android.util.Log.i("AuraMovieTest", "frames=$sampled durationMs=${SystemClock.uptimeMillis()-start-3000} preview=$enablePreview candidates=$candidates")
                    if (enablePreview) assertTrue("An upcoming keyframe produced a depth candidate", candidates > 0)
                    assertTrue("Collected $sampled stereo frames in the steady playback window", sampled >= 700)
                } finally {
                    preview?.cancelAndJoin()
                    player.release()
                    renderer.close()
                }
            }
        }
        Unit
    }

}
