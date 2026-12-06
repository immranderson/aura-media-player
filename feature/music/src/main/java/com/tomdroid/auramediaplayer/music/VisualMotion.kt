package com.tomdroid.auramediaplayer.music

import kotlin.math.exp

internal data class WaveContour(val fundamental: Float, val second: Float, val third: Float) {
    companion object { val Flat = WaveContour(0f, 0f, 0f) }
}

internal data class VisualSignal(val levels: Levels, val contour: WaveContour, val spectrum: ChannelSpectrum, val amplitude: WaveAmplitude)

/** Each renderer owns its envelope. Short attacks keep the beat and longer releases ease into silence. */
internal class VisualMotion {
    private var previousFrame = AudioFrame.Quiet
    private var contourTarget = WaveContour.Flat
    private var time = Long.MIN_VALUE
    private var signal = VisualSignal(Levels.Quiet, WaveContour.Flat, ChannelSpectrum.Quiet, WaveAmplitude.Silent)

    val hasEnergy: Boolean
        get() = signal.levels.let { maxOf(it.bass, it.mid, it.high, it.onset) > .004f } ||
            signal.contour.let { maxOf(it.fundamental, it.second, it.third) > .004f } ||
            FrequencyBand.entries.indices.any { signal.spectrum.combined(it) > .004f }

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
            ChannelSpectrum(
                Bands.of { ease(signal.spectrum.left[it], frame.spectrum.left[it], 74f, 240f) },
                Bands.of { ease(signal.spectrum.right[it], frame.spectrum.right[it], 74f, 240f) },
            ),
            WaveAmplitude(
                ease(signal.amplitude.peak, frame.amplitude.peak, 21f, 145f),
                ease(signal.amplitude.rms, frame.amplitude.rms, 48f, 230f),
            ),
        )
        return signal
    }
}

/** Drive window and Full Space from elapsed render time so playback seeks never move the camera. */
internal class VisualClock {
    private var previous = Long.MIN_VALUE
    private var wasRunning = false
    private var elapsed = 0.0

    fun advance(now: Long, running: Boolean, speed: Float = 1f): Long {
        if (running && wasRunning) elapsed += (now - previous).coerceIn(0L, 100L) * speed.toDouble()
        previous = now
        wasRunning = running
        return elapsed.toLong()
    }
}
