package com.tomdroid.auramediaplayer.cinema

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.SurfaceEntity
import java.nio.FloatBuffer
import java.nio.IntBuffer

/** One compositor surface for all visible grips. The native pinch quads use the
 * same rectangles but never repaint or compete with the movie as visible icons. */
internal class CinemaGripLayer private constructor(val node: SurfaceEntity, private val regions: List<GrabRegion>) {
    private val styles = mutableMapOf<GrabRegion, GripStyle>()

    @SuppressLint("RestrictedApi")
    fun layout(handles: HandleLayout) {
        val positions = FloatArray(regions.size * 12)
        val uv = FloatArray(regions.size * 8)
        val indices = IntArray(regions.size * 6)
        val front = regions.maxOf { handles.center(it).z }
        for ((i, region) in regions.withIndex()) {
            val center = handles.center(region)
            val halfW = region.handleWidth * handles.scale(region) * .5f
            val halfH = region.handleHeight * handles.scale(region) * .5f
            for (j in 0..3) {
                val x = j % 2
                val y = j / 2
                val v = i * 4 + j
                positions[v * 3] = center.x + (2 * x - 1) * halfW
                positions[v * 3 + 1] = center.y + (2 * y - 1) * halfH
                positions[v * 3 + 2] = center.z - front
                uv[v * 2] = (i % 4 + x) / 4f
                uv[v * 2 + 1] = (i / 4 + 1 - y) / 4f
            }
            for (j in QUAD.indices) indices[i * 6 + j] = i * 4 + QUAD[j]
        }
        node.shape = SurfaceEntity.Shape.CustomMesh(SurfaceEntity.Shape.TriangleMesh(
            FloatBuffer.wrap(positions), FloatBuffer.wrap(uv), IntBuffer.wrap(indices)))
        node.setPose(Pose(Vector3(0f, 0f, front)))
    }

    fun style(region: GrabRegion, style: GripStyle) {
        if (styles.getOrDefault(region, GripStyle.IDLE) == style) return
        styles[region] = style
        val surface = node.getSurface()
        val canvas = surface.lockCanvas(null)
        try { paint(canvas, regions, styles) } finally { surface.unlockCanvasAndPost(canvas) }
    }

    companion object {
        private val QUAD = intArrayOf(0, 1, 2, 2, 1, 3)
        fun create(session: Session, root: Entity, regions: List<GrabRegion>, handles: HandleLayout): CinemaGripLayer {
            val node = paintedOverlay(session, root, FloatSize2d(1f, 1f), IntSize2d(768, 400)) {
                paint(it, regions, emptyMap())
            }
            try { return CinemaGripLayer(node, regions).also { it.layout(handles) } }
            catch (e: RuntimeException) { node.detachFromScene(); throw e }
        }

        private fun paint(canvas: Canvas, regions: List<GrabRegion>, styles: Map<GrabRegion, GripStyle>) {
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            val width = canvas.width / 4f
            val height = canvas.height / 4f
            for ((i, region) in regions.withIndex()) {
                canvas.save()
                canvas.translate(i % 4 * width, i / 4 * height)
                val artworkWidth = if (region.horizontalBar) 188f else 112f
                canvas.scale(width / artworkWidth, height / 100f)
                drawGrip(canvas, region, styles[region] ?: GripStyle.IDLE, artworkWidth, 100f)
                canvas.restore()
            }
        }
    }
}
