package com.tomdroid.auramediaplayer.cinema

import androidx.xr.runtime.math.Vector3
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.sin

internal const val MAX_CURVE_DEGREES = 360
internal const val MAX_VERTICAL_CURVE = 180
internal const val MIN_SCREEN_SCALE = 0.1f
internal const val CINEMA_VIEW_DISTANCE = 1.5f

internal fun scaledScreen(current: Float, factor: Float): Float {
    val scale = current * factor
    return if (scale.isFinite()) scale.coerceAtLeast(MIN_SCREEN_SCALE) else current
}

internal fun planarSpan(separation: Vector3, depthAxis: Vector3): Float =
    (separation - depthAxis * (separation dot depthAxis)).length

internal data class CinemaMesh(val positions: FloatArray, val uv: FloatArray, val indices: IntArray) {
    val vertices by lazy(LazyThreadSafetyMode.NONE) {
        Array(positions.size / 3) { i -> Vector3(positions[3*i], positions[3*i+1], positions[3*i+2]) }
    }
}

/** The two centerlines retain the physical arc length of the source image. */
internal class CinemaSurface(
    val width: Float,
    val height: Float,
    degrees: Int,
    private val viewDistance: Float = CINEMA_VIEW_DISTANCE,
    verticalDegrees: Int = 0,
) {
    private val halfAngle = Math.toRadians(kotlin.math.abs(degrees.coerceIn(-360, 360)).toDouble()) / 2
    private val sign = if (degrees < 0) -1 else 1
    private val radius = if (halfAngle == 0.0) 0.0 else width / (2 * halfAngle)
    private val verticalAngle = Math.toRadians(verticalDegrees.coerceIn(-MAX_VERTICAL_CURVE, MAX_VERTICAL_CURVE).toDouble())
    private val verticalRadius = if (verticalAngle == 0.0) 0.0 else height / verticalAngle
    // Equal signed radii give a sphere. Limit the taper for unequal radii so the poles never fold inside out.
    private val taper = if (radius == 0.0) 0.0 else (sign * verticalRadius / radius).coerceIn(0.0, 1.0)
    val chordHeight = if (verticalAngle == 0.0) height else (2 * verticalRadius * sin(verticalAngle / 2)).toFloat()
    val chordWidth = if (radius == 0.0) width else (2 * radius * sin(minOf(halfAngle, Math.PI / 2))).toFloat()
    val edgeDepth get() = pointAt(0.5f, 0f).z
    private val verticalEdgeDepth = pointAt(0f, 0.5f).z
    val depthSpan = abs(edgeDepth) + abs(verticalEdgeDepth)
    val controlDepth = maxOf(0f, edgeDepth, verticalEdgeDepth, pointAt(0.5f, 0.5f).z).coerceAtMost(viewDistance * 0.55f)

    fun pointAt(horizontal: Float, vertical: Float): Vector3 {
        val theta = 2 * horizontal * halfAngle
        val phi = vertical * verticalAngle
        val sag = 2 * sin(phi / 2) * sin(phi / 2)
        val latitudeScale = 1 - taper * sag
        val x = if (radius == 0.0) (horizontal * width).toDouble() else radius * sin(theta)
        val y = if (verticalAngle == 0.0) (vertical * height).toDouble() else verticalRadius * sin(phi)
        val z = sign * radius * 2 * sin(theta / 2) * sin(theta / 2)
        return Vector3((x * latitudeScale).toFloat(), y.toFloat(), (z * latitudeScale + verticalRadius * sag).toFloat())
    }

    // Keep the grips on the reachable half of a rolled surface, clear of the seam and poles.
    fun handlePoint(region: GrabRegion): Vector3 {
        fun visibleFraction(angle: Double, signedRadius: Double, depthBudget: Double): Float {
            if (angle == 0.0) return 1f
            val limit = if (signedRadius < 0) kotlin.math.acos(-signedRadius / (viewDistance - signedRadius))
                else kotlin.math.acos((1 - depthBudget / signedRadius).coerceIn(0.0, 1.0))
            return (minOf(angle, limit) / angle).toFloat()
        }
        val budget = viewDistance * 0.55
        val x = visibleFraction(halfAngle, sign * radius, if (verticalRadius > 0) budget / 2 else budget)
        val y = visibleFraction(abs(verticalAngle) / 2, verticalRadius, if (radius > 0 && sign > 0) budget / 2 else budget)
        val polarLimit = if (taper > 0 && verticalAngle != 0.0) (Math.PI * 0.7 / abs(verticalAngle)).toFloat() else 1f
        return pointAt(region.x * x, region.y * minOf(y, polarLimit))
    }

    fun depthAt(x: Float): Float {
        if (radius == 0.0) return 0f
        val offset = x.toDouble().coerceIn(-radius, radius)
        return (sign * offset * offset / (radius + sqrt((radius * radius - offset * offset).coerceAtLeast(0.0)))).toFloat()
    }

    private fun angleAt(point: Vector3) = kotlin.math.atan2(point.x.toDouble(), radius - sign * point.z)

    fun hit(origin: Vector3, direction: Vector3, margin: Float = 0f): Vector3? {
        if (verticalAngle != 0.0) return mesh().hit(origin, direction)
        val vertical = height * 0.5f + margin
        if (radius == 0.0) {
            if (direction.z >= -0.0001f || origin.z <= 0f) return null
            val point = origin + direction * (-origin.z / direction.z)
            return point.takeIf { kotlin.math.abs(it.x) <= width / 2 + margin && kotlin.math.abs(it.y) <= vertical }
        }
        val dx = direction.x.toDouble()
        val dz = direction.z.toDouble()
        val x = origin.x.toDouble()
        val z = origin.z.toDouble()
        val a = dx * dx + dz * dz
        if (a < 1e-12) return null
        val center = sign * radius
        val b = x * dx + (z - center) * dz
        val c = x * x + z * (z - 2 * center)
        val discriminant = b * b - a * c
        if (discriminant < 0) return null
        val root = sqrt(discriminant)
        val q = -b - Math.copySign(root, b)
        if (q == 0.0) return null
        fun intersection(time: Double): Vector3? {
            if (time <= 0 || !time.isFinite()) return null
            val point = origin + direction * time.toFloat()
            return point.takeIf { kotlin.math.abs(it.y) <= vertical &&
                kotlin.math.abs(angleAt(it)) <= halfAngle + margin / radius + 1e-6 }
        }
        return intersection(minOf(q / a, c / q)) ?: intersection(maxOf(q / a, c / q))
    }

    private val cachedMesh by lazy(LazyThreadSafetyMode.NONE) { buildMesh() }
    fun mesh(): CinemaMesh = cachedMesh

    private fun buildMesh(): CinemaMesh {
        val sectors = when {
            radius == 0.0 -> 1
            verticalAngle == 0.0 -> 96
            else -> kotlin.math.ceil(halfAngle * 24).toInt().coerceAtLeast(4)
        }
        val rows = if (verticalAngle == 0.0) 1 else kotlin.math.ceil(abs(verticalAngle) * 12).toInt().coerceAtLeast(4)
        val stride = rows + 1
        val positions = FloatArray((sectors + 1) * stride * 3)
        val uv = FloatArray((sectors + 1) * stride * 2)
        val indices = IntArray(sectors * rows * 6)
        for (column in 0..sectors) {
            val u = column.toFloat() / sectors
            for (row in 0..rows) {
                val v = row.toFloat() / rows
                val vertex = column * stride + row
                val point = pointAt(u - 0.5f, v - 0.5f)
                positions[vertex * 3] = point.x
                positions[vertex * 3 + 1] = point.y
                positions[vertex * 3 + 2] = point.z
                uv[vertex * 2] = u
                uv[vertex * 2 + 1] = v
            }
        }
        fun writeCell(cell: Int, at: Int) {
            val bottom = (cell / rows) * stride + cell % rows
            indices[at] = bottom
            indices[at + 1] = bottom + stride
            indices[at + 2] = bottom + 1
            indices[at + 3] = bottom + 1
            indices[at + 4] = bottom + stride
            indices[at + 5] = bottom + stride + 1
        }
        if (rows > 1) {
            val distances = FloatArray(sectors * rows) { cell ->
                val point = pointAt((cell / rows + 0.5f) / sectors - 0.5f, (cell % rows + 0.5f) / rows - 0.5f)
                val z = point.z - viewDistance
                point.x * point.x + point.y * point.y + z * z
            }
            distances.indices.sortedByDescending { distances[it] }.forEachIndexed { i, cell -> writeCell(cell, i * 6) }
            return CinemaMesh(positions, uv, indices)
        }
        // The Aura composites overlapping triangles of a video layer in submission order.
        // Draw the far wall first so a closed outward wrap shows its unbroken front face.
        val edgesFirst = radius >= sign * viewDistance
        for (index in 0 until sectors) {
            val pair = if (edgesFirst) index / 2 else (sectors - 1 - index) / 2
            val column = if (index % 2 == 0) pair else sectors - 1 - pair
            writeCell(column, index * 6)
        }
        return CinemaMesh(positions, uv, indices)
    }
}

// Intersect the triangles submitted to the compositor. All arithmetic in the hot loop is scalar.
private fun CinemaMesh.hit(origin: Vector3, direction: Vector3): Vector3? {
    val p = positions
    var nearest = Float.POSITIVE_INFINITY
    for (i in indices.indices step 3) {
        val a = indices[i] * 3
        val b = indices[i + 1] * 3
        val c = indices[i + 2] * 3
        val bx = p[b] - p[a]
        val by = p[b + 1] - p[a + 1]
        val bz = p[b + 2] - p[a + 2]
        val cx = p[c] - p[a]
        val cy = p[c + 1] - p[a + 1]
        val cz = p[c + 2] - p[a + 2]
        val hx = direction.y * cz - direction.z * cy
        val hy = direction.z * cx - direction.x * cz
        val hz = direction.x * cy - direction.y * cx
        val det = bx * hx + by * hy + bz * hz
        if (abs(det) < 1e-10f) continue
        val sx = origin.x - p[a]
        val sy = origin.y - p[a + 1]
        val sz = origin.z - p[a + 2]
        val u = (sx * hx + sy * hy + sz * hz) / det
        if (u < -1e-5f || u > 1.00001f) continue
        val qx = sy * bz - sz * by
        val qy = sz * bx - sx * bz
        val qz = sx * by - sy * bx
        val v = (direction.x * qx + direction.y * qy + direction.z * qz) / det
        if (v < -1e-5f || u + v > 1.00001f) continue
        val t = (cx * qx + cy * qy + cz * qz) / det
        if (t > 0 && t < nearest) nearest = t
    }
    return if (nearest.isFinite()) origin + direction * nearest else null
}

/** The same rectangles position the painted targets and resolve finger rays on the front plane. */
internal class HandleLayout(surface: CinemaSurface, distance: Float) {
    // Measure the grip rectangles on a common projection plane, then place each flat
    // plate just in front of the visible movie triangles beneath its entire footprint.
    private val centers = GrabRegion.entries.filter { it.painted }.associateWith { region ->
        val point = surface.handlePoint(region)
        point * (CINEMA_VIEW_DISTANCE / (distance - point.z))
    }

    // Keep the same angular size at every seat. On tightly folded or miniature movies,
    // shrink only enough to leave a gap between adjacent native interaction rectangles.
    private val projectedScale: Float = run {
        var fit = 1f
        val regions = centers.keys.toList()
        for ((i, first) in regions.withIndex()) {
            for (j in i + 1 until regions.size) {
                val second = regions[j]
                val delta = centers.getValue(first) - centers.getValue(second)
                val apartX = 2f * abs(delta.x) / (first.handleWidth + second.handleWidth)
                val apartY = 2f * abs(delta.y) / (first.handleHeight + second.handleHeight)
                fit = minOf(fit, .90f * maxOf(apartX, apartY))
            }
        }
        fit
    }

    private data class Plate(val center: Vector3, val scale: Float)
    private val plates = centers.mapValues { (region, aim) ->
        val halfWidth = region.handleWidth * projectedScale * .5f
        val halfHeight = region.handleHeight * projectedScale * .5f
        val depth = surface.mesh().frontDepth(distance,
            (aim.x - halfWidth) / CINEMA_VIEW_DISTANCE, (aim.x + halfWidth) / CINEMA_VIEW_DISTANCE,
            (aim.y - halfHeight) / CINEMA_VIEW_DISTANCE, (aim.y + halfHeight) / CINEMA_VIEW_DISTANCE,
            surface.handlePoint(region).z) + GRIP_CLEARANCE
        val projection = (distance - depth) / CINEMA_VIEW_DISTANCE
        Plate(Vector3(aim.x * projection, aim.y * projection, depth), projectedScale * projection)
    }
    fun center(region: GrabRegion): Vector3 = plates.getValue(region).center
    fun scale(region: GrabRegion): Float = plates.getValue(region).scale

    fun hit(origin: Vector3, direction: Vector3, previous: GrabRegion? = null): GrabRegion? {
        var nearest: GrabRegion? = null
        var best = Float.POSITIVE_INFINITY
        for ((region, plate) in plates) {
            val center = plate.center
            if (abs(direction.z) < .0001f) continue
            val t = (center.z - origin.z) / direction.z
            if (t <= 0f) continue
            val extra = if (previous == region) 0.018f else 0f
            val dx = abs(origin.x + direction.x * t - center.x) / ((region.handleWidth * 0.5f + extra) * plate.scale)
            val dy = abs(origin.y + direction.y * t - center.y) / ((region.handleHeight * 0.5f + extra) * plate.scale)
            val score = dx * dx + dy * dy
            if (dx <= 1f && dy <= 1f && score < best) {
                nearest = region
                best = score
            }
        }
        return nearest
    }
}

internal const val GRIP_CLEARANCE = .002f

internal val GrabRegion.handleWidth get() = if (horizontalBar) .22f else .15f
internal val GrabRegion.handleHeight get() = .14f

internal fun cinemaMesh(width: Float, height: Float, degrees: Int): CinemaMesh =
    CinemaSurface(width, height, degrees).mesh()

/** Project on the plane captured on press, including after the aim ray leaves the handle. */
internal fun dragOnPlane(origin: Vector3, direction: Vector3, start: Vector3): Vector3? {
    if (direction.z >= -0.0001f) return null
    val distance = (start.z - origin.z) / direction.z
    if (distance <= 0f || !distance.isFinite()) return null
    return origin + direction * distance - start
}
