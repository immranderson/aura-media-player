package com.tomdroid.auramediaplayer.music

import androidx.xr.runtime.math.Vector3
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.exp

internal enum class ListeningScene(val title: String, val shaderId: Float) {
    KALEIDOSCOPE("Pulse kaleidoscope", 3f), HELIX("Helix flight", 1f), PRISM("Prism tunnel", 2f), RESONANCE("Resonance", 0f), CAMP("Constellation Camp", 4f), AURORA("Aurora Lake", 5f), GARDEN("Terrariums", 0f)
}

/** Latch travel beyond the dead zone so moving back to the start cannot turn a drag into a tap. */
internal class ListeningGesture {
    private var origin = Vector3.Zero
    private var forward = Vector3.Forward
    private var pitch = 0f
    private var startZoom = 1f
    private var dragged = false
    fun start(point: Vector3, ray: Vector3, zoom: Float) {
        origin = point
        forward = ray.toNormalized()
        pitch = asin(forward.y.coerceIn(-1f, 1f))
        startZoom = zoom
        dragged = false
    }
    fun move(point: Vector3, ray: Vector3): Float {
        val angle = asin(ray.toNormalized().y.coerceIn(-1f, 1f)) - pitch
        val reach = (point - origin) dot forward
        val delta = angle * 2.7f + reach * 3f
        if (abs(delta) > .065f) dragged = true
        return if (dragged) (startZoom * exp(delta)).coerceIn(.45f, 3f) else startZoom
    }
    val isTap get() = !dragged
}
