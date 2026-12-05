package com.tomdroid.auramediaplayer.spatial

import androidx.xr.runtime.math.Vector3
import kotlin.math.pow

fun smoothingFraction(elapsedMillis: Long, halfLifeMillis: Float): Float =
    1f - 0.5f.pow(elapsedMillis.coerceIn(0L, 100L) / halfLifeMillis)

fun pointAtReach(origin: Vector3, direction: Vector3, reach: Float): Vector3 =
    if (direction.length > .0001f) origin + direction.toNormalized() * reach else origin

/** A pointer can move one object until it releases or that object leaves the scene. */
class PointerCapture<P : Any, O : Any> {
    private val owners = mutableMapOf<P, O>()

    fun acquire(pointer: P, owner: O): Boolean {
        if (pointer in owners || owner in owners.values) return false
        owners[pointer] = owner
        return true
    }

    fun release(pointer: P, owner: O) {
        if (owners[pointer] == owner) owners.remove(pointer)
    }
}

fun hitsVolume(origin: Vector3, direction: Vector3, halfSize: Vector3, round: Boolean): Boolean {
    if (direction.length < .0001f) return false
    if (round) {
        val localOrigin = Vector3(origin.x / halfSize.x, origin.y / halfSize.y, origin.z / halfSize.z)
        val localRay = Vector3(direction.x / halfSize.x, direction.y / halfSize.y, direction.z / halfSize.z)
        val closest = (-(localOrigin dot localRay) / (localRay dot localRay)).coerceAtLeast(0f)
        return (localOrigin + localRay * closest).length <= 1f
    }
    var near = 0f
    var far = Float.POSITIVE_INFINITY
    fun clip(position: Float, ray: Float, extent: Float): Boolean {
        if (kotlin.math.abs(ray) < .00001f) return kotlin.math.abs(position) <= extent
        val first = (-extent - position) / ray
        val second = (extent - position) / ray
        near = maxOf(near, minOf(first, second))
        far = minOf(far, maxOf(first, second))
        return near <= far
    }
    return clip(origin.x, direction.x, halfSize.x) && clip(origin.y, direction.y, halfSize.y) &&
        clip(origin.z, direction.z, halfSize.z)
}
