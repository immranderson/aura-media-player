package com.tomdroid.auramediaplayer.music

import kotlin.math.exp

internal enum class ListeningScene(val title: String, val shaderId: Float, val rhythm: RhythmStyle? = null) {
    KALEIDOSCOPE("Pulse kaleidoscope", 3f), HELIX("Helix Flight", 1f), PRISM("Prism tunnel", 2f),
    RESONANCE("Resonance", 0f), CAMP("Constellation Camp", 4f), AURORA("Aurora Lake", 5f), GARDEN("Terrariums", 0f),
    COMET("Comet Run", 0f, RhythmStyle.COMET), CIRCUIT("Signal Circuit", 1f, RhythmStyle.CIRCUIT),
    STEPS("Step Grid", 2f, RhythmStyle.STEPS),
}

/** A drag stays a drag through release even if the pointer returns to its starting position. */
internal class ListeningGesture(private val startZoom: Float) {
    var isTap = true
        private set

    fun move(vertical: Float, beyondTapSlop: Boolean): Float {
        if (beyondTapSlop) isTap = false
        return (startZoom * exp(2.2f * vertical)).coerceIn(.45f, 3f)
    }
}
