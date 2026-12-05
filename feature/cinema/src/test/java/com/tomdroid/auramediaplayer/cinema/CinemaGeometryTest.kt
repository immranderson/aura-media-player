package com.tomdroid.auramediaplayer.cinema

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaGeometryTest {
    @Test
    fun curvedScreenKeepsCenterAndBringsBothEdgesForward() {
        val mesh = cinemaMesh(2f, 1f, 90)
        val rightEdge = mesh.positions.size - 6
        val center = rightEdge / 2
        assertEquals(0f, mesh.positions[center], 0.0001f)
        assertEquals(0f, mesh.positions[center + 2], 0.0001f)
        assertEquals(-mesh.positions[0], mesh.positions[rightEdge], 0.0001f)
        assertEquals(mesh.positions[2], mesh.positions[rightEdge + 2], 0.0001f)
        assertTrue(mesh.positions[2] > 0f)
        assertEquals(1f, mesh.positions[center + 4] - mesh.positions[center + 1], 0.0001f)
    }

    @Test
    fun flatScreenSpansTheFullTextureAndUsesValidTriangles() {
        val mesh = cinemaMesh(2f, 1f, 0)
        assertEquals(-1f, mesh.positions[0], 0.0001f)
        assertEquals(1f, mesh.positions[mesh.positions.size - 6], 0.0001f)
        assertTrue(mesh.positions.indices.filter { it % 3 == 2 }.all { mesh.positions[it] == 0f })
        assertEquals(0f, mesh.uv.first(), 0.0001f)
        assertEquals(1f, mesh.uv.last(), 0.0001f)
        assertTrue(mesh.indices.all { it in 0 until mesh.positions.size / 3 })
    }

    @Test
    fun resizingHasNoWindowSizeCapAndRejectsOverflow() {
        val afterRepeatedGrowth = (1..50).fold(1f) { scale, _ -> scaledScreen(scale, 1.25f) }
        assertTrue(afterRepeatedGrowth > 50_000f)
        assertEquals(MIN_SCREEN_SCALE, scaledScreen(1f, 0.001f), 0f)
        assertEquals(Float.MAX_VALUE, scaledScreen(Float.MAX_VALUE, 1.25f), 0f)
    }
}
