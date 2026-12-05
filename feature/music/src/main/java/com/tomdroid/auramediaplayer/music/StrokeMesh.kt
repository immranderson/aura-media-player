package com.tomdroid.auramediaplayer.music

import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.sqrt

/** Batches changing polylines into a mesh with a solid center, translucent halo and soft edges. */
internal class StrokeMesh(maxPoints: Int) {
    private val vertices = FloatArray(maxPoints * VERTICES_PER_POINT * 2)
    private val colors = IntArray(maxPoints * VERTICES_PER_POINT)
    private val indices = ShortArray(maxPoints * (VERTICES_PER_POINT - 1) * 6)
    private val points = FloatArray(256)
    private val offsets = FloatArray(VERTICES_PER_POINT)
    private val gradient = IntArray(VERTICES_PER_POINT)
    private val ink = Paint().apply { color = android.graphics.Color.WHITE }
    private var vertexCount = 0
    private var indexCount = 0
    private var pointCount = 0
    private var edgeCount = VERTICES_PER_POINT

    fun reset() {
        vertexCount = 0
        indexCount = 0
        pointCount = 0
    }

    fun begin(color: Int, opacity: Float, width: Float, halo: Float) {
        finishLine()
        val radius = width * .5f
        val rgb = color and 0x00ffffff
        val alpha = (255 * opacity).toInt().coerceIn(0, 255)
        val solid = (alpha shl 24) or rgb
        if (halo > 0f) {
            edgeCount = 6
            val rim = ((alpha * .23f).toInt() shl 24) or rgb
            offsets[0] = -radius - halo - 1f
            offsets[1] = -radius - .8f
            offsets[2] = -radius
            offsets[3] = radius
            offsets[4] = radius + .8f
            offsets[5] = radius + halo + 1f
            gradient[0] = rgb
            gradient[1] = rim
            gradient[2] = solid
            gradient[3] = solid
            gradient[4] = rim
            gradient[5] = rgb
        } else {
            edgeCount = 4
            offsets[0] = -radius - 1f
            offsets[1] = -radius
            offsets[2] = radius
            offsets[3] = radius + 1f
            gradient[0] = rgb
            gradient[1] = solid
            gradient[2] = solid
            gradient[3] = rgb
        }
    }

    fun point(x: Float, y: Float, connected: Boolean) {
        if (!connected) finishLine()
        if (pointCount > 0) {
            val last = 2 * (pointCount - 1)
            if (points[last] == x && points[last + 1] == y) return
        }
        val slot = pointCount++ * 2
        points[slot] = x
        points[slot + 1] = y
    }

    fun draw(canvas: Canvas) {
        finishLine()
        if (indexCount == 0) return
        canvas.drawVertices(Canvas.VertexMode.TRIANGLES, vertexCount * 2, vertices, 0,
            null, 0, colors, 0, indices, 0, indexCount, ink)
    }

    private fun finishLine() {
        if (pointCount < 2) {
            pointCount = 0
            return
        }
        for (point in 0 until pointCount) {
            val slot = point * 2
            val previous = (point - 1).coerceAtLeast(0) * 2
            val next = (point + 1).coerceAtMost(pointCount - 1) * 2
            val dx = points[next] - points[previous]
            val dy = points[next + 1] - points[previous + 1]
            val inverseLength = 1f / sqrt((dx * dx + dy * dy).coerceAtLeast(.0001f))
            val nx = -dy * inverseLength
            val ny = dx * inverseLength
            val base = vertexCount
            for (edge in 0 until edgeCount) {
                val at = vertexCount++ * 2
                vertices[at] = points[slot] + nx * offsets[edge]
                vertices[at + 1] = points[slot + 1] + ny * offsets[edge]
                colors[base + edge] = gradient[edge]
            }
            if (point == 0) continue
            for (edge in 0 until edgeCount - 1) {
                val a = base - edgeCount + edge
                val b = base + edge
                indices[indexCount++] = a.toShort()
                indices[indexCount++] = b.toShort()
                indices[indexCount++] = (a + 1).toShort()
                indices[indexCount++] = (a + 1).toShort()
                indices[indexCount++] = b.toShort()
                indices[indexCount++] = (b + 1).toShort()
            }
        }
        pointCount = 0
    }

    private companion object {
        const val VERTICES_PER_POINT = 6
    }
}
