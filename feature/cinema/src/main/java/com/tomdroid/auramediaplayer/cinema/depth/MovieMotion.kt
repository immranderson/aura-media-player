package com.tomdroid.auramediaplayer.cinema.depth

import java.nio.ByteBuffer
import kotlin.math.abs

/** Tracks image translation between decoded frames using a small RGB thumbnail in GL UV space. */
internal class MovieMotion {
    private var previous = IntArray(WIDTH * HEIGHT)
    private var current = IntArray(WIDTH * HEIGHT)
    private val scores = FloatArray((SEARCH * 2 + 1) * (SEARCH * 2 + 1))
    private var ready = false
    private var x = 0f
    private var y = 0f

    data class Frame(
        val x: Float = 0f,
        val y: Float = 0f,
        val residual: Float = 0f,
        val cut: Boolean = false,
        private val pixels: IntArray = IntArray(0),
    ) {
        fun matchesPreview(reference: Frame): Boolean {
            if (pixels.size != WIDTH * HEIGHT || reference.pixels.size != pixels.size) return false
            var difference = 0L
            for (i in pixels.indices step 3) {
                val a = pixels[i]
                val b = reference.pixels[i]
                difference += abs((a shr 16) - (b shr 16)) + abs((a shr 8 and 255) - (b shr 8 and 255)) + abs((a and 255) - (b and 255))
            }
            return difference < ((pixels.size + 2) / 3) * 3 * 12
        }

        fun patchError(reference: Frame, centerX: Int, centerY: Int, dx: Int, dy: Int): Float {
            var error = 0
            var count = 0
            if (pixels.isEmpty() || reference.pixels.isEmpty()) return 48f
            for (row in centerY - 3..centerY + 3 step 2) {
                if (row !in 0 until HEIGHT || row - dy !in 0 until HEIGHT) continue
                for (column in centerX - 3..centerX + 3 step 2) {
                    if (column !in 0 until WIDTH || column - dx !in 0 until WIDTH) continue
                    val a = pixels[row * WIDTH + column]
                    val b = reference.pixels[(row - dy) * WIDTH + column - dx]
                    error += abs((a shr 16) - (b shr 16))
                    error += (abs((a shr 8 and 255) - (b shr 8 and 255)) + abs((a and 255) - (b and 255))) / 2
                    count++
                }
            }
            // A candidate with little overlap cannot predict newly exposed pixels.
            return if (count < 8) 48f else error.toFloat() / count + (16 - count) * .6f
        }
    }

    fun reset() {
        ready = false
        x = 0f
        y = 0f
    }

    fun update(rgba: ByteBuffer): Frame {
        for (i in current.indices) {
            val offset = i * 4
            val red = rgba.get(offset).toInt() and 255
            val green = rgba.get(offset + 1).toInt() and 255
            val blue = rgba.get(offset + 2).toInt() and 255
            val luma = (red + 2 * green + blue) / 4
            current[i] = (luma shl 16) or (((red - green + 256) / 2) shl 8) or ((blue - green + 256) / 2)
        }
        val frame = (if (ready) align() else Frame()).copy(pixels = current.copyOf())
        val old = previous
        previous = current
        current = old
        ready = true
        return frame
    }

    private fun align(): Frame {
        var bestX = 0
        var bestY = 0
        val stationary = score(0, 0)
        scores[index(0, 0)] = stationary
        var best = stationary
        for (dy in -SEARCH..SEARCH) {
            for (dx in -SEARCH..SEARCH) {
                if (dx == 0 && dy == 0) continue
                val difference = score(dx, dy)
                scores[index(dx, dy)] = difference
                val penalty = .6f * (abs(dx) + abs(dy))
                if (difference + penalty < best) {
                    best = difference + penalty
                    bestX = dx
                    bestY = dy
                }
            }
        }
        val residual = scores[index(bestX, bestY)]
        val cut = residual > 35f && (stationary > 47f || residual > stationary * .80f)
        if (cut) {
            x = 0f
            y = 0f
        } else if (residual < 28f && stationary - best > 1.2f) {
            val dx = refine(bestX, residual, scores.getOrNull(index(bestX - 1, bestY)), scores.getOrNull(index(bestX + 1, bestY)))
            val dy = refine(bestY, residual, scores.getOrNull(index(bestX, bestY - 1)), scores.getOrNull(index(bestX, bestY + 1)))
            x += dx / WIDTH
            y += dy / HEIGHT
        }
        return Frame(x, y, residual, cut)
    }

    private fun refine(displacement: Int, center: Float, lower: Float?, upper: Float?): Float {
        if (abs(displacement) == SEARCH || lower == null || upper == null) return displacement.toFloat()
        val curvature = lower + upper - 2f * center
        if (curvature < 1f) return displacement.toFloat()
        return displacement + (.5f * (lower - upper) / curvature).coerceIn(-.5f, .5f)
    }

    private fun score(dx: Int, dy: Int): Float {
        var error = 0
        var count = 0
        for (row in SEARCH until HEIGHT - SEARCH step 2) {
            for (column in SEARCH until WIDTH - SEARCH step 2) {
                val a = current[row * WIDTH + column]
                val b = previous[(row - dy) * WIDTH + column - dx]
                error += abs((a shr 16) - (b shr 16))
                error += (abs((a shr 8 and 255) - (b shr 8 and 255)) + abs((a and 255) - (b and 255))) / 2
                count++
            }
        }
        return error.toFloat() / count
    }

    private fun index(dx: Int, dy: Int) = (dy + SEARCH) * (SEARCH * 2 + 1) + dx + SEARCH

    companion object {
        const val WIDTH = 32
        const val HEIGHT = 20
        private const val SEARCH = 3
    }
}
