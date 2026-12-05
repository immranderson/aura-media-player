package com.tomdroid.auramediaplayer.cinema

import com.tomdroid.auramediaplayer.spatial.smoothingFraction

/** Filter the span before resizing the scene, since the two pointers can arrive separately. */
internal class SpreadZoom(private val span: Float, private val scale: Float, now: Long) {
    private val deadZone = (span * .045f).coerceIn(.008f, .024f)
    private var older = span
    private var previous = span
    private var filtered = scale
    private var lastFrame = now

    fun sample(distance: Float, now: Long): Float {
        val elapsed = now - lastFrame
        if (elapsed < 12L || !distance.isFinite()) return filtered
        lastFrame = now
        val stable = distance.coerceIn(minOf(previous, older), maxOf(previous, older))
        older = previous
        previous = distance
        val target = scaledScreen(scale, 1f + afterDeadZone(stable - span, deadZone) / span)
        // A delayed XR callback should resume the zoom without trying to catch up in one frame.
        filtered += (target - filtered) * smoothingFraction(elapsed.coerceAtMost(32L), 68f)
        return filtered
    }
}
