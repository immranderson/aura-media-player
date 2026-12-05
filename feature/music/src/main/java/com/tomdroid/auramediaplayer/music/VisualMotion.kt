package com.tomdroid.auramediaplayer.music

import kotlin.math.exp

internal data class WaveContour(val fundamental: Float, val second: Float, val third: Float) {
    companion object { val Flat = WaveContour(0f, 0f, 0f) }
}

internal data class VisualSignal(val levels: Levels, val contour: WaveContour)

/** Each renderer owns its envelope. Short attacks keep the beat and longer releases ease into silence. */
internal class VisualMotion {
    private var previousFrame = AudioFrame.Quiet
    private var contourTarget = WaveContour.Flat
    private var time = Long.MIN_VALUE
    private var signal = VisualSignal(Levels.Quiet, WaveContour.Flat)

    val hasEnergy: Boolean
        get() = signal.levels.let { maxOf(it.bass, it.mid, it.high, it.onset) > .004f } ||
            signal.contour.let { maxOf(it.fundamental, it.second, it.third) > .004f }

    fun sample(frame: AudioFrame, now: Long): VisualSignal {
        val elapsed = if (time == Long.MIN_VALUE) 33f else (now - time).coerceIn(0L, 100L).toFloat()
        time = now
        if (previousFrame !== frame) {
            contourTarget = frame.contour()
            previousFrame = frame
        }
        fun ease(from: Float, to: Float, attack: Float, release: Float): Float {
            val rate = if (to > from) attack else release
            val value = from + (to - from) * (1f - exp(-elapsed / rate))
            return if (to == 0f && value < .004f) 0f else value
        }
        val bands = signal.levels
        val target = frame.levels
        val contour = signal.contour
        signal = VisualSignal(
            Levels(
                ease(bands.bass, target.bass, 35f, 190f),
                ease(bands.mid, target.mid, 70f, 215f),
                ease(bands.high, target.high, 75f, 175f),
                ease(bands.onset, target.onset, 28f, 205f),
            ),
            WaveContour(
                ease(contour.fundamental, contourTarget.fundamental, 64f, 200f),
                ease(contour.second, contourTarget.second, 78f, 200f),
                ease(contour.third, contourTarget.third, 92f, 200f),
            ),
        )
        return signal
    }
}
