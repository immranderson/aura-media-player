package com.tomdroid.auramediaplayer.music

import android.annotation.SuppressLint
import androidx.xr.scenecore.SurfaceEntity
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The mesh and shader share the same angular mapping. Extra texels face the initial view. */
@SuppressLint("RestrictedApi")
internal fun listeningPanorama(): SurfaceEntity.Shape {
    val columns = 128
    val rows = 64
    val positions = FloatBuffer.allocate((columns + 1) * (rows + 1) * 3)
    val texture = FloatBuffer.allocate((columns + 1) * (rows + 1) * 2)
    val triangles = IntBuffer.allocate(columns * rows * 6)
    for (row in 0..rows) {
        val v = row.toFloat() / rows
        val latitude = (0.5 - v) * PI
        val elevation = latitude - .27 * sin(2.0 * latitude)
        for (column in 0..columns) {
            val u = column.toFloat() / columns
            val longitude = (u - .5) * 2.0 * PI
            val azimuth = longitude - .56 * sin(longitude)
            val radial = if (row == 0 || row == rows) 0.0 else 18.0 * cos(elevation)
            val x = if (column == 0 || column == columns) 0.0 else -radial * sin(azimuth)
            positions.put(x.toFloat()).put((18.0 * sin(elevation)).toFloat()).put((-radial * cos(azimuth)).toFloat())
            // SceneCore custom meshes sample the canvas surface from the bottom edge.
            texture.put(u).put(1f - v)
            if (row < rows && column < columns) {
                val top = row * (columns + 1) + column
                val bottom = top + columns + 1
                triangles.put(top).put(top + 1).put(bottom)
                triangles.put(bottom).put(top + 1).put(bottom + 1)
            }
        }
    }
    positions.flip()
    texture.flip()
    triangles.flip()
    return SurfaceEntity.Shape.CustomMesh(SurfaceEntity.Shape.TriangleMesh(positions, texture, triangles))
}
