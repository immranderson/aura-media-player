package com.tomdroid.auramediaplayer.cinema.depth

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/** Matches small regions against the frame that produced the depth map, after accounting for camera motion. */
internal class LocalDepthMotion {
    private val pixels = ByteBuffer.allocateDirect(COLUMNS * ROWS * 4)
    private val filtered = FloatArray(COLUMNS * ROWS * 3)
    private var previousReference: MovieMotion.Frame? = null
    private var previousTime = 0L

    fun encode(frame: MovieMotion.Frame, reference: MovieMotion.Frame, now: Long): ByteBuffer {
        pixels.clear()
        val changedReference = previousReference !== reference
        val elapsed = (now - previousTime).coerceIn(0L, 100L)
        val alpha = if (changedReference) 1f else 1f - exp(-elapsed / 28f)
        val confidenceLoss = if (changedReference) 1f else 1f - exp(-elapsed / 9f)
        previousReference = reference
        previousTime = now
        val cameraX = (frame.x - reference.x) * MovieMotion.WIDTH
        val cameraY = (frame.y - reference.y) * MovieMotion.HEIGHT
        for (row in 0 until ROWS) {
            for (column in 0 until COLUMNS) {
                val x = ((column + .5f) * MovieMotion.WIDTH / COLUMNS).toInt()
                val y = ((row + .5f) * MovieMotion.HEIGHT / ROWS).toInt()
                val match = match(frame, reference, x, y, cameraX, cameraY)
                val offset = (row * COLUMNS + column) * 3
                filtered[offset] += (match.dx - filtered[offset]) * alpha
                filtered[offset + 1] += (match.dy - filtered[offset + 1]) * alpha
                val trust = match.confidence - filtered[offset + 2]
                filtered[offset + 2] += trust * if (trust < 0f) confidenceLoss else alpha
                pixels.put(byte(.5f + filtered[offset] / (2 * SEARCH)))
                pixels.put(byte(.5f + filtered[offset + 1] / (2 * SEARCH)))
                pixels.put(byte(filtered[offset + 2]))
                pixels.put(0xff.toByte())
            }
        }
        pixels.flip()
        return pixels
    }

    internal data class Match(val dx: Float, val dy: Float, val confidence: Float)

    internal fun match(frame: MovieMotion.Frame, reference: MovieMotion.Frame, x: Int, y: Int,
                       cameraX: Float, cameraY: Float): Match {
        // Keep the camera's fractional shift when there is no local motion.
        val baseX = cameraX.roundToInt()
        val baseY = cameraY.roundToInt()
        val stationary = frame.patchError(reference, x, y, baseX, baseY)
        var cost = stationary
        var bestError = stationary
        var localX = 0
        var localY = 0
        for (dy in -SEARCH..SEARCH) for (dx in -SEARCH..SEARCH) {
            if (dx == 0 && dy == 0) continue
            val error = frame.patchError(reference, x, y, baseX + dx, baseY + dy)
            // A small improvement on a repeating texture is weak evidence for a different velocity.
            val candidate = error + 1.6f * (abs(dx) + abs(dy))
            if (candidate < cost) {
                cost = candidate
                bestError = error
                localX = dx
                localY = dy
            }
        }
        val improvement = ((stationary - cost) / 12f).coerceIn(0f, 1f)
        val mismatch = ((bestError - 11f) / 30f).coerceIn(0f, 1f)
        return Match(localX * improvement, localY * improvement, 1f - mismatch * mismatch * (3f - 2f * mismatch))
    }

    private fun byte(value: Float): Byte = (value.coerceIn(0f, 1f) * 255f).roundToInt().toByte()

    companion object {
        const val COLUMNS = 5
        const val ROWS = 4
        const val SEARCH = 3
    }
}
