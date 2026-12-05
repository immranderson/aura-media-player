package com.tomdroid.auramediaplayer.music

import androidx.xr.runtime.math.Vector3
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.exp
import kotlin.math.sign

internal enum class ListeningScene(val title: String, val shaderId: Float, val rhythm: RhythmStyle? = null) {
    KALEIDOSCOPE("Pulse kaleidoscope", 3f), HELIX("Helix Flight", 1f), PRISM("Prism tunnel", 2f),
    RESONANCE("Resonance", 0f), CAMP("Constellation Camp", 4f), AURORA("Aurora Lake", 5f), GARDEN("Terrariums", 0f),
    COMET("Comet Run", 0f, RhythmStyle.COMET), CIRCUIT("Signal Circuit", 1f, RhythmStyle.CIRCUIT),
    STEPS("Step Grid", 2f, RhythmStyle.STEPS),
}

/** Latch travel beyond the dead zone so moving back to the start cannot turn a drag into a tap. */
internal class ListeningGesture {
    private var origin = Vector3.Zero
    private var pitch = 0f
    private var startZoom = 1f
    private var fromHand = false
    private var dragged = false

    fun start(point: Vector3, ray: Vector3, zoom: Float, fromHand: Boolean = false) {
        origin = point
        pitch = pitchOf(ray)
        startZoom = zoom
        this.fromHand = fromHand
        dragged = false
    }

    fun move(point: Vector3, ray: Vector3): Float {
        val delta = if (fromHand) (point.y - origin.y) * 2.85f else (pitchOf(ray) - pitch) * 2.4f
        val travel = abs(delta)
        val deadZone = .085f
        if (travel > deadZone) dragged = true
        val adjustment = sign(delta) * (travel - deadZone).coerceAtLeast(0f)
        return (startZoom * exp(adjustment)).coerceIn(.45f, 3f)
    }

    private fun pitchOf(ray: Vector3) = asin(ray.toNormalized().y.coerceIn(-1f, 1f))
    val isTap get() = !dragged
}
