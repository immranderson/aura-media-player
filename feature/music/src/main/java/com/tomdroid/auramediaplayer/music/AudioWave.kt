package com.tomdroid.auramediaplayer.music

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class WaveAmplitude(
    val peak: Float,
    val rms: Float,
    val positive: Float = peak,
    val negative: Float = peak,
) {
    // RMS gives the body of the wave. The difference between peak and RMS supplies the crest.
    val height get() = (1.2f * sqrt(rms) + .54f * (peak - rms)).coerceIn(0f, 1f)
    companion object { val Silent = WaveAmplitude(0f, 0f) }
}

/** Peak envelopes on a fixed media-time grid. Interpolation scrolls the track past the audible playhead. */
internal class AudioWave private constructor(
    private val heights: FloatArray,
    private val positive: FloatArray,
    private val negative: FloatArray,
    private val playheadOffsetMs: Long,
) {
    fun textureOrigin(): Float = playheadOffsetMs.toFloat() / STEP_MS + .5f

    fun copyTexturePixels(pixels: IntArray) {
        fun byte(value: Float) = (value.coerceIn(0f, 1f) * 255).roundToInt()
        for (i in heights.indices) {
            pixels[i] = (0xff shl 24) or (byte(positive[i]) shl 16) or (byte(negative[i]) shl 8) or byte(heights[i])
        }
    }

    fun height(secondsAhead: Float): Float {
        val slot = ((secondsAhead * 1000 + playheadOffsetMs) / STEP_MS).coerceIn(0f, heights.lastIndex.toFloat())
        val first = floor(slot).toInt()
        val fraction = slot - first
        return heights[first] + fraction * (heights[minOf(first + 1, heights.lastIndex)] - heights[first])
    }

    companion object {
        const val STEP_MS = 65
        const val SAMPLE_COUNT = 52
        private const val HISTORY_MS = 650L
        val Silent = AudioWave(FloatArray(SAMPLE_COUNT), FloatArray(SAMPLE_COUNT), FloatArray(SAMPLE_COUNT), HISTORY_MS)

        fun from(frames: List<TimedAudioFrame>, playhead: Long): AudioWave {
            if (frames.isEmpty()) return Silent
            val start = playhead - Math.floorMod(playhead, STEP_MS.toLong()) - HISTORY_MS
            val heights = FloatArray(SAMPLE_COUNT)
            val positive = FloatArray(SAMPLE_COUNT)
            val negative = FloatArray(SAMPLE_COUNT)
            var frameIndex = 0
            for (slot in heights.indices) {
                val center = start + slot * STEP_MS
                while (frameIndex < frames.size && frames[frameIndex].time < center - STEP_MS) frameIndex++
                var sample = frameIndex
                while (sample < frames.size && frames[sample].time <= center + STEP_MS) {
                    val frame = frames[sample++]
                    val sound = frame.audio.amplitude
                    val weight = 1f - .45f * abs(frame.time - center).toFloat() / STEP_MS
                    heights[slot] = maxOf(heights[slot], sound.height * weight)
                    positive[slot] = maxOf(positive[slot], sqrt(sound.positive) * weight)
                    negative[slot] = maxOf(negative[slot], sqrt(sound.negative) * weight)
                }
            }
            return AudioWave(heights, positive, negative, playhead - start)
        }
    }
}
