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

    @Test
    fun fastMotionRetiresStaleDepthBeforeSteadyShotsDo() {
        assertEquals(1f, depthFreshness(65, residual = 28f), 0f)
        assertTrue(depthFreshness(125, residual = 28f) < .45f)
        assertEquals(0f, depthFreshness(165, residual = 28f), 0f)
        assertEquals(1f, depthFreshness(125, residual = 4f), 0f)
        assertEquals(0f, depthFreshness(260, residual = 4f), 0f)
    }

    @Test
    fun alignsAMovingSubjectWithoutShiftingTheStaticBackground() {
        val motion = MovieMotion()
        val original = scene(5)
        val moving = original.copyOf()
        for (y in 5..15) for (x in 5..15) {
            moving[y * MovieMotion.WIDTH + x] = original[y * MovieMotion.WIDTH + x - 2]
        }
        val reference = motion.update(frame(original))
        val current = motion.update(frame(moving))
        val local = LocalDepthMotion()
        val subject = local.match(current, reference, 10, 10, 0f, 0f)
        val background = local.match(current, reference, 24, 10, 0f, 0f)
        assertEquals(2f, subject.dx, .15f)
        assertEquals(0f, subject.dy, .15f)
        assertEquals(1f, subject.confidence, .05f)
        assertEquals(0f, background.dx, 0f)
        assertEquals(1f, background.confidence, .05f)
    }

    @Test
    fun inverseDepthScaleEasesWithinAShotAndResetsAtACut() {
        val normalization = DepthNormalization()
        val start = normalization.update(25f, 105f, shot = 1, time = 0)
        assertEquals(25f, start.low, 0f)
        val eased = normalization.update(50f, 185f, shot = 1, time = 100)
        assertTrue(eased.low in 25f..35f)
        assertTrue(eased.scale < start.scale)
        val newShot = normalization.update(50f, 185f, shot = 2, time = 116)
        assertEquals(50f, newShot.low, 0f)
        assertEquals(255f / 135f, newShot.scale, .001f)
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
