package com.tomdroid.auramediaplayer.music

import android.graphics.Path
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sin

/** Projects only the points we draw, using the same angles as the XR mesh. */
internal class VisualProjection {
    var width = 1f
    var height = 1f
    private var surround = false
    private var zoom = 1f
    private var x = 0f
    private var y = 0f
    private var started = false

    fun configure(width: Int, height: Int, surround: Boolean, zoom: Float) {
        this.width = width.toFloat()
        this.height = height.toFloat()
        this.surround = surround
        this.zoom = zoom
    }

    fun start() {
        started = false
    }

    fun line(path: Path, worldX: Float, worldY: Float, depth: Float) =
        trace(worldX, worldY, depth) { x, y, connected ->
            if (connected) path.lineTo(x, y) else path.moveTo(x, y)
        }

    fun line(mesh: StrokeMesh, worldX: Float, worldY: Float, depth: Float) =
        trace(worldX, worldY, depth, mesh::point)

    /** A line crossing the rear seam continues at the opposite texture edge. */
    private inline fun trace(worldX: Float, worldY: Float, depth: Float, point: (Float, Float, Boolean) -> Unit) {
        if (!surround && depth <= .28f) {
            started = false
            return
        }
        val worldZoom = 1f / zoom
        val screenX: Float
        val screenY: Float
        if (surround) {
            val horizontal = worldX * worldZoom
            val vertical = worldY * worldZoom
            val azimuth = atan2(horizontal, depth)
            val elevation = atan2(vertical, hypot(horizontal, depth))
            screenX = (.5f + unwrap(azimuth, longitude) / FULL_CIRCLE) * width
            screenY = (.5f - unwrap(elevation, latitude) / HALF_CIRCLE) * height
        } else {
            val scale = height * .78f * worldZoom / depth
            screenX = width * .5f + worldX * scale
            screenY = height * .5f - worldY * scale
        }
        if (!started) {
            point(screenX, screenY, false)
            started = true
        } else if (surround && kotlin.math.abs(screenX - x) > width / 2) {
            val right = x > screenX
            val edge = if (right) width else 0f
            val opposite = if (right) 0f else width
            val wrappedX = screenX + if (right) width else -width
            val seamY = if (wrappedX == x) y else y + (screenY - y) * (edge - x) / (wrappedX - x)
            point(edge, seamY, true)
            point(opposite, seamY, false)
            point(screenX, screenY, true)
        } else {
            point(screenX, screenY, true)
        }
        x = screenX
        y = screenY
    }

    private companion object {
        val HALF_CIRCLE = PI.toFloat()
        val FULL_CIRCLE = (2 * PI).toFloat()
        val longitude = inverseWarp(PI, .56, 1)
        val latitude = inverseWarp(PI / 2, .27, 2)

        fun inverseWarp(limit: Double, strength: Double, harmonic: Int) = FloatArray(2049) { index ->
            val target = (index - 1024) * limit / 1024
            var low = -limit
            var high = limit
            repeat(20) {
                val middle = (low + high) / 2
                if (middle - strength * sin(harmonic * middle) < target) low = middle else high = middle
            }
            ((low + high) / 2).toFloat()
        }

        fun unwrap(angle: Float, table: FloatArray): Float {
            val max = table.last()
            val slot = ((angle / max + 1f) * 1024f).coerceIn(0f, 2048f)
            val first = slot.toInt()
            return table[first] + (slot - first) * (table[minOf(first + 1, 2048)] - table[first])
        }
    }
}
