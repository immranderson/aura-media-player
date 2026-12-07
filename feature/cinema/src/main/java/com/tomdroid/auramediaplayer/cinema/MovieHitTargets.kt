package com.tomdroid.auramediaplayer.cinema

import android.util.Log
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.InteractableComponent
import androidx.xr.scenecore.SurfaceEntity
import kotlin.math.abs
import kotlin.math.ceil

/** SceneCore's native quads supply hits even when the decoded video mesh cannot receive input. */
internal class MovieHitTargets(
    private val session: Session,
    private val root: Entity,
    private val onEvent: (InputEvent, SurfaceEntity) -> Unit,
) {
    private class Target(val node: SurfaceEntity, var size: FloatSize2d, var pose: Pose, var enabled: Boolean = false)
    private val targets = mutableListOf<Target>()
    private var used = 0
    val attached get() = used > 0 && targets.size >= used

    fun nodes(): List<SurfaceEntity> = targets.take(used).map { it.node }

    fun layout(surface: CinemaSurface, horizontal: Int, vertical: Int, visible: Boolean) {
        val tiles = movieHitTiles(surface, horizontal, vertical)
        used = tiles.size
        for ((index, tile) in tiles.withIndex()) {
            if (index == targets.size) {
                val target = runCatching { create(tile) }
                    .onFailure { Log.w("AuraScreen", "Could not create native movie hit target $index", it) }
                    .getOrNull() ?: break
                targets += target
            }
            val target = targets[index]
            if (target.size != tile.size) {
                target.node.shape = SurfaceEntity.Shape.Quad(tile.size)
                target.size = tile.size
            }
            if (target.pose != tile.pose) {
                target.node.setPose(tile.pose)
                target.pose = tile.pose
            }
        }
        setVisible(visible)
    }

    fun setVisible(visible: Boolean) {
        for ((index, target) in targets.withIndex()) {
            val enabled = visible && index < used
            if (enabled != target.enabled) {
                target.node.setEnabled(enabled)
                target.enabled = enabled
            }
        }
    }

    private fun create(tile: MovieHitTile): Target {
        // A nearly transparent buffer keeps this a drawn layer without competing with the video.
        val node = paintedOverlay(session, root, tile.size, IntSize2d(16, 16)) {
            it.drawColor(0x01000000)
        }
        try {
            node.setPose(tile.pose)
            node.useCinemaCirclePointer(session)
            check(node.addComponent(InteractableComponent.create(session) { onEvent(it, node) }))
            return Target(node, tile.size, tile.pose)
        } catch (error: RuntimeException) {
            node.parent = null
            throw error
        }
    }

    fun close() {
        for (target in targets) {
            runCatching {
                target.node.removeAllComponents()
                target.node.parent = null
            }
        }
        targets.clear()
        used = 0
    }
}

internal data class MovieHitTile(val size: FloatSize2d, val pose: Pose)

/** Approximate the curved surface with overlapping native quads. Input still intersects the exact movie. */
internal fun movieHitTiles(surface: CinemaSurface, horizontal: Int, vertical: Int): List<MovieHitTile> {
    val columns = ceil(abs(horizontal) / 65f).toInt().coerceAtLeast(1)
    val rows = ceil(abs(vertical) / 55f).toInt().coerceAtLeast(1)
    return List(columns * rows) { index ->
        val column = index % columns
        val row = index / columns
        val left = column.toFloat() / columns - .5f
        val right = (column + 1f) / columns - .5f
        val bottom = row.toFloat() / rows - .5f
        val top = (row + 1f) / rows - .5f
        val u = (left + right) * .5f
        val v = (bottom + top) * .5f
        val center = surface.pointAt(u, v)
        val across = (surface.pointAt(right, v) - surface.pointAt(left, v)).toNormalized()
        val up = (surface.pointAt(u, top) - surface.pointAt(u, bottom)).toNormalized()
        val normal = (across cross up).toNormalized()
        val verticalAxis = normal cross across
        val points = listOf(surface.pointAt(left, bottom), surface.pointAt(left, top),
            surface.pointAt(right, bottom), surface.pointAt(right, top),
            surface.pointAt(left, v), surface.pointAt(right, v), surface.pointAt(u, bottom), surface.pointAt(u, top))
        // Tangent planes meet curved edges at an angle. Give neighboring tiles a small overlap.
        val halfWidth = points.maxOf { abs((it - center) dot across) }
        val halfHeight = points.maxOf { abs((it - center) dot verticalAxis) }
        val padding = if (columns == 1 && rows == 1) 1f else 1.17f
        MovieHitTile(
            FloatSize2d(halfWidth * 2f * padding, halfHeight * 2f * padding),
            Pose(center + normal * .003f, Quaternion.fromLookTowards(-normal, verticalAxis)),
        )
    }
}
