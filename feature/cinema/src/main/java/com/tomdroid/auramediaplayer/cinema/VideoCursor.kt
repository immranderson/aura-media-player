package com.tomdroid.auramediaplayer.cinema

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi
import androidx.xr.scenecore.SurfaceEntity

/** A non-interactive video overlay. The system pointer still owns input and hit testing. */
internal class VideoCursor private constructor(private val node: SurfaceEntity) {
    private var position: Vector3? = null

    fun pointAt(hit: Vector3?) {
        if (hit == null) {
            if (position != null) node.setEnabled(false)
            position = null
            return
        }
        val desired = hit + Vector3(0f, 0f, 0.009f)
        node.setPose(Pose(desired))
        if (position == null) node.setEnabled(true)
        position = desired
    }

    companion object {
        fun create(session: Session, parent: Entity): VideoCursor {
            val node = paintedOverlay(session, parent, FloatSize2d(0.038f, 0.038f), IntSize2d(64, 64)) { canvas ->
                val x = canvas.width * 0.5f
                val y = canvas.height * 0.5f
                val radius = minOf(x, y)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(x, y, radius, intArrayOf(Color.WHITE, 0x99FFFFFF.toInt(), Color.TRANSPARENT),
                        floatArrayOf(0f, 0.26f, 1f), Shader.TileMode.CLAMP)
                }
                canvas.drawCircle(x, y, radius, paint)
            }
            return VideoCursor(node)
        }
    }
}

/** The transparent padding around each painted icon is part of its native pinch target. */
internal fun edgeGrip(session: Session, parent: Entity, region: GrabRegion, inputOnly: Boolean): SurfaceEntity {
    val pixels = IntSize2d(if (region.horizontalBar) 188 else 112, 100)
    return paintedOverlay(session, parent, FloatSize2d(region.handleWidth, region.handleHeight), if (inputOnly) IntSize2d(16, 16) else pixels) {
        if (inputOnly) it.drawColor(0x01000000) else drawGrip(it, region, GripStyle.IDLE)
    }
}

internal enum class GripStyle { IDLE, HOVER, HELD }

internal fun paintGrip(node: SurfaceEntity, region: GrabRegion, style: GripStyle) {
    val surface = node.getSurface()
    val canvas = surface.lockCanvas(null)
    try {
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        drawGrip(canvas, region, style)
    } finally {
        surface.unlockCanvasAndPost(canvas)
    }
}

internal fun drawGrip(canvas: Canvas, region: GrabRegion, style: GripStyle,
    width: Float = canvas.width.toFloat(), height: Float = canvas.height.toFloat()) {
    val cx = width * .5f
    val cy = height * .5f
    canvas.translate(cx, cy)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    // The visible plate shows where a pinch will land, even before a hand hovers.
    paint.color = when (style) {
        GripStyle.IDLE -> 0xb51b1b1b.toInt()
        GripStyle.HOVER -> 0xe6324248.toInt()
        GripStyle.HELD -> 0xef245565.toInt()
    }
    canvas.drawRoundRect(-cx + 2f, -cy + 2f, cx - 2f, cy - 2f, 18f, 18f, paint)
    val ink = when (style) {
        GripStyle.IDLE -> Color.WHITE
        GripStyle.HOVER -> 0xffb8f3ff.toInt()
        GripStyle.HELD -> 0xff65deff.toInt()
    }
    val path = Path()
    if (region.bends) {
        canvas.scale(1.45f, 1.45f)
        path.moveTo(-12f, -6f)
        path.quadTo(0f, 1f, 12f, -6f)
        path.lineTo(12f, 8f)
        path.quadTo(0f, 16f, -12f, 8f)
        path.close()
        if (region.verticalCurve) path.transform(android.graphics.Matrix().apply { setRotate(90f) })
        path.moveTo(-5f, -17f); path.lineTo(0f, -21f); path.lineTo(5f, -17f)
        path.moveTo(-5f, 20f); path.lineTo(0f, 24f); path.lineTo(5f, 20f)
    } else if (region.corner) {
        canvas.scale(2 * region.x, -2 * region.y)
        canvas.translate(17f, 17f)
        path.moveTo(-36f, 0f)
        path.lineTo(-6f, 0f)
        path.quadTo(0f, 0f, 0f, -6f)
        path.lineTo(0f, -36f)
    } else {
        if (!region.horizontalBar) canvas.rotate(90f)
        val halfBar = if (region.horizontalBar) cx * .70f else cy * .66f
        path.moveTo(-halfBar, 0f)
        path.lineTo(halfBar, 0f)
    }
    paint.style = Paint.Style.STROKE
    paint.color = 0xe514171a.toInt()
    paint.strokeWidth = if (style == GripStyle.IDLE) 9f else 14f
    canvas.drawPath(path, paint)
    paint.color = ink
    paint.strokeWidth = when (style) { GripStyle.IDLE -> 6f; GripStyle.HOVER -> 8f; GripStyle.HELD -> 10f }
    canvas.drawPath(path, paint)
}

@OptIn(ExperimentalSurfaceEntityPixelDimensionsApi::class)
internal fun paintedOverlay(
    session: Session, parent: Entity, size: FloatSize2d, pixels: IntSize2d, draw: (Canvas) -> Unit,
): SurfaceEntity {
    val node = SurfaceEntity.create(session, shape = SurfaceEntity.Shape.Quad(size), parent = parent)
    try {
        node.setEnabled(false)
        node.setSurfacePixelDimensions(pixels)
        val surface = node.getSurface()
        val canvas = surface.lockCanvas(null)
        try {
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            draw(canvas)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
        return node
    } catch (error: Throwable) {
        node.parent = null
        throw error
    }
}

internal const val PLAYBACK_RADIUS_FRACTION = 62f / 128f

internal fun paintPlayback(node: SurfaceEntity, pause: Boolean, hovered: Boolean = false) {
    val surface = node.getSurface()
    val canvas = surface.lockCanvas(null)
    try {
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.scale(canvas.width / 128f, canvas.height / 128f)
        ink.color = if (hovered) 0xe6535353.toInt() else 0x99181818.toInt()
        canvas.drawCircle(64f, 64f, 128f * PLAYBACK_RADIUS_FRACTION, ink)
        ink.color = 0xddffffff.toInt()
        if (pause) {
            canvas.drawRoundRect(44f, 39f, 58f, 89f, 3f, 3f, ink)
            canvas.drawRoundRect(70f, 39f, 84f, 89f, 3f, 3f, ink)
        } else {
            canvas.drawPath(Path().apply { moveTo(49f, 36f); lineTo(90f, 64f); lineTo(49f, 92f); close() }, ink)
        }
    } finally {
        surface.unlockCanvasAndPost(canvas)
    }
}
