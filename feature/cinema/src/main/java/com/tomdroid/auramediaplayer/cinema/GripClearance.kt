package com.tomdroid.auramediaplayer.cinema

import androidx.xr.runtime.math.Vector3

/** Largest movie Z within a grip's viewing pyramid. Clipping accounts for triangles
 * crossing the plate even when all three vertices fall outside its footprint. */
internal fun CinemaMesh.frontDepth(
    eyeZ: Float, left: Float, right: Float, bottom: Float, top: Float, initial: Float,
): Float {
    var front = initial
    var polygon = Array(8) { Vector3.Zero }
    var clipped = Array(8) { Vector3.Zero }
    // Include both eyes' rays past the plate edge. The extra width grows only for
    // geometry nearer than the anchor, leaving flat screens exactly 2 mm apart.
    val eyeSlope = .036f / (eyeZ - initial).coerceAtLeast(.05f)
    fun side(p: Vector3, plane: Int): Float {
        val reach = eyeZ - p.z
        return when (plane) {
            0 -> p.x - left * reach + eyeSlope * (p.z - initial)
            1 -> right * reach - p.x + eyeSlope * (p.z - initial)
            2 -> p.y - bottom * reach
            else -> top * reach - p.y
        }
    }
    for (triangle in indices.indices step 3) {
        val a = indices[triangle]
        val b = indices[triangle + 1]
        val c = indices[triangle + 2]
        if (maxOf(positions[3*a+2], positions[3*b+2], positions[3*c+2]) <= front) continue
        polygon[0] = vertices[a]
        polygon[1] = vertices[b]
        polygon[2] = vertices[c]
        var count = 3
        for (plane in 0..3) {
            if (count == 0) break
            var n = 0
            var last = polygon[count - 1]
            var before = side(last, plane)
            for (i in 0 until count) {
                val next = polygon[i]
                val after = side(next, plane)
                if (before < 0f && after > 0f || before > 0f && after < 0f) {
                    clipped[n++] = last + (next - last) * (before / (before - after))
                }
                if (after >= 0f) clipped[n++] = next
                last = next
                before = after
            }
            val swap = polygon
            polygon = clipped
            clipped = swap
            count = n
        }
        for (i in 0 until count) front = maxOf(front, polygon[i].z)
    }
    return front.coerceAtMost(eyeZ - .05f)
}
