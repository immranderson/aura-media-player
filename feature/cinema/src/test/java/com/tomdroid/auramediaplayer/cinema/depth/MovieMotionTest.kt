package com.tomdroid.auramediaplayer.cinema.depth

import java.nio.ByteBuffer
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MovieMotionTest {
    @Test
    fun tracksCameraMotionAcrossFrames() {
        val motion = MovieMotion()
        val scene = scene(1)
        assertFalse(motion.update(frame(scene)).cut)

        val first = motion.update(frame(scene, x = 2, y = -1))
        assertFalse(first.cut)
        assertEquals(2f / MovieMotion.WIDTH, first.x, .012f)
        assertEquals(-1f / MovieMotion.HEIGHT, first.y, .012f)

        val second = motion.update(frame(scene, x = 3, y = -2))
        assertFalse(second.cut)
        assertEquals(3f / MovieMotion.WIDTH, second.x, .012f)
        assertEquals(-2f / MovieMotion.HEIGHT, second.y, .012f)
    }

    @Test
    fun aCutClearsMotionAndSeekStartsWithNoHistory() {
        val motion = MovieMotion()
        val first = scene(1)
        val second = scene(2)
        motion.update(frame(first))
        motion.update(frame(first, x = 2))
        val cut = motion.update(frame(second))
        assertTrue(cut.cut)
        assertEquals(0f, cut.x, 0f)
        assertFalse(motion.update(frame(second)).cut)

        motion.reset()
        val afterSeek = motion.update(frame(first))
        assertFalse(afterSeek.cut)
        assertEquals(0f, afterSeek.x, 0f)
    }

    @Test
    fun detectsChromaCutsAtEqualLuminance() {
        val motion = MovieMotion()
        val pixels = MovieMotion.WIDTH * MovieMotion.HEIGHT
        motion.update(frame(IntArray(pixels) { 0xff0000 }))
        assertTrue(motion.update(frame(IntArray(pixels) { 0x0000ff })).cut)
    }

    private fun scene(seed: Int): IntArray {
        val random = Random(seed)
        return IntArray(MovieMotion.WIDTH * MovieMotion.HEIGHT) { random.nextInt(0x1000000) }
    }

    private fun frame(pixels: IntArray, x: Int = 0, y: Int = 0): ByteBuffer {
        val width = MovieMotion.WIDTH
        val height = MovieMotion.HEIGHT
        val rgba = ByteBuffer.allocate(width * height * 4)
        for (row in 0 until height) {
            for (column in 0 until width) {
                val rgb = pixels[(row - y).coerceIn(0, height - 1) * width + (column - x).coerceIn(0, width - 1)]
                rgba.put((rgb shr 16).toByte())
                rgba.put((rgb shr 8).toByte())
                rgba.put(rgb.toByte())
                rgba.put(-1)
            }
        }
        return rgba.flip() as ByteBuffer
    }
}
