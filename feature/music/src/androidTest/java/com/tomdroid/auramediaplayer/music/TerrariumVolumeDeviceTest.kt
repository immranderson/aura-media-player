package com.tomdroid.auramediaplayer.music

import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.xr.runtime.math.Vector3
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TerrariumVolumeDeviceTest {
    @Test fun galaxyAndNebulaRenderParallaxAndTurnAroundTheVolume() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ImageReader.newInstance(VOLUME_WIDTH, VOLUME_HEIGHT, PixelFormat.RGBA_8888, 2).use { output ->
            for (globe in listOf(false, true)) {
                val painter = TerrariumVolumePainter(context, globe)
                val front = VolumeEyes(Vector3(-.21f, .1f, 4f), Vector3(.21f, .1f, 4f))
                val side = VolumeEyes(Vector3(4f, .1f, .21f), Vector3(4f, .1f, -.21f))
                val back = VolumeEyes(Vector3(.21f, .1f, -4f), Vector3(-.21f, .1f, -4f))
                val frontPixels = render(output, painter, front)
                val sidePixels = render(output, painter, side)
                val backPixels = render(output, painter, back)
                val bassPixels = render(output, painter, front, Levels(1f, .2f, .2f, 0f))
                val frontLeft = frontPixels.eye(false)
                val frontRight = frontPixels.eye(true)
                val sideLeft = sidePixels.eye(false)
                val backLeft = backPixels.eye(false)
                assertTrue("Visible front face is translucent and contains structure", frontLeft.count { it in 20..250 } > 1000)
                assertTrue("Cameras on either side of the nose produce different projections", delta(frontLeft, frontRight) > 8_000)
                assertTrue("The side face has a different view of the interior", delta(frontLeft, sideLeft) > 60_000)
                assertTrue("The back exposes a different view of the same density field", delta(frontLeft, backLeft) > 60_000)
                assertTrue("The clouds respond to bass at a stationary viewpoint", delta(frontLeft, bassPixels.eye(false)) > 10_000)
                assertTrue("The volume leaves transparent space around it",
                    listOf(frontLeft, sideLeft, backLeft).all { it.first() == 0 && it.last() == 0 })
            }
        }
    }

    private suspend fun render(
        output: ImageReader, painter: TerrariumVolumePainter, eyes: VolumeEyes, levels: Levels = Levels.Quiet,
    ): IntArray {
        val canvas = output.surface.lockHardwareCanvas()
        try {
            painter.draw(canvas, checkNotNull(VolumeProjection.from(eyes, 1.8f)), levels, 0f)
        } finally {
            output.surface.unlockCanvasAndPost(canvas)
        }
        return withTimeout(5_000L) {
            var image: Image? = output.acquireLatestImage()
            while (image == null) {
                delay(10L)
                image = output.acquireLatestImage()
            }
            image.use {
                val plane = it.planes.single()
                IntArray(VOLUME_WIDTH * VOLUME_HEIGHT) { index ->
                    val offset = index / VOLUME_WIDTH * plane.rowStride + index % VOLUME_WIDTH * plane.pixelStride
                    plane.buffer.get(offset + 3).toInt() and 255
                }
            }
        }
    }

    private fun IntArray.eye(right: Boolean) = IntArray(VOLUME_SIDE * VOLUME_SIDE) { index ->
        val row = index / VOLUME_SIDE
        val x = index % VOLUME_SIDE + if (right) VOLUME_SIDE else 0
        this[row * VOLUME_WIDTH + x]
    }

    private fun delta(a: IntArray, b: IntArray) = a.indices.sumOf { abs(a[it] - b[it]) }
}
