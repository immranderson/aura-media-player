package com.tomdroid.auramediaplayer.cinema

import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectScreenControlsTest {
    @Test
    fun bothHandsCanHitEveryVisibleHandleOnFlatCurvedAndOversizedMovies() {
        for (width in listOf(0.38f, 1.15f, 3f, 12f)) {
            for (curve in listOf(-360, -220, -80, 0, 80, 150, 220, 360)) {
                val distance = 1.5f
                val surface = CinemaSurface(width, width * 9f / 16f, curve)
                val handles = HandleLayout(surface, distance)
                for (region in GrabRegion.entries.filter { it.painted }) {
                    val center = handles.center(region)
                    val reach = distance - center.z
                    val edge = surface.handlePoint(region)
                    assertEquals(edge.x / (distance - edge.z), center.x / reach, 0.0001f)
                    assertEquals(edge.y / (distance - edge.z), center.y / reach, 0.0001f)
                    for (x in listOf(-0.2f, 0.2f)) {
                        val hand = Vector3(x, -0.15f, 1.1f)
                        assertEquals(region, handles.hit(hand, (center - hand).toNormalized()))
                    }
                }
            }
        }
    }

    @Test
    fun aSmallAimShiftAtPinchTimeKeepsTheHighlightedHandle() {
        val handles = HandleLayout(CinemaSurface(1.15f, 0.65f, 75), 1.5f)
        val eye = Vector3(0f, 0f, 1.5f)
        val edge = handles.center(GrabRegion.CURVE)
        val near = edge + Vector3((GrabRegion.CURVE.handleWidth / 2 + 0.009f) * handles.scale, 0f, 0f)
        assertNull(handles.hit(eye, near - eye))
        assertEquals(GrabRegion.CURVE, handles.hit(eye, near - eye, GrabRegion.CURVE))
        assertNull(handles.hit(eye, Vector3.Forward, GrabRegion.CURVE))
    }

    @Test
    fun equalRadiiProduceASphereAndEitherBendRemainsPickable() {
        val eye = Vector3(0f, 0f, 1.5f)
        for (vertical in listOf(-90, 0, 90)) {
            for (horizontal in listOf(-180, 0, 180)) {
                val surface = CinemaSurface(Math.PI.toFloat(), (Math.PI / 2).toFloat(), horizontal, verticalDegrees = vertical)
                val point = surface.pointAt(0.16f, -0.22f)
                if (horizontal == vertical * 2 && vertical != 0) {
                    val center = Vector3(0f, 0f, if (vertical > 0) 1f else -1f)
                    assertEquals(1f, (point - center).length, 0.0001f)
                }
                val hit = surface.hit(eye, (point - eye).toNormalized())
                assertNotNull(hit)
                assertTrue((hit!! - point).length < 0.003f)
            }
        }
    }

    @Test
    fun wrappingPreservesTheHeightAndTheAspectOfTheUnrolledImage() {
        for (aspect in listOf(16f / 9f, 4f / 3f, 2.39f, 9f / 16f)) {
            for (width in listOf(1f, 4f, 16f)) {
                for (degrees in listOf(-360, -225, -45, 0, 45, 85, 150, 225, 360)) {
                    val surface = CinemaSurface(width, width / aspect, degrees)
                    val mesh = surface.mesh()
                    var arcLength = 0f
                    var previous: Vector3? = null
                    val columns = mesh.positions.size / 6
                    for (col in 0 until columns) {
                        val offset = col * 6
                        val bottom = Vector3(mesh.positions[offset], mesh.positions[offset + 1], mesh.positions[offset + 2])
                        assertEquals(surface.height, mesh.positions[offset + 4] - bottom.y, 0.00001f)
                        assertEquals(col.toFloat() / (columns - 1), mesh.uv[col * 4], 0.00001f)
                        previous?.let { arcLength += (bottom - it).length }
                        previous = bottom
                    }
                    assertEquals(aspect, arcLength / surface.height, 0.001f)
                    if (kotlin.math.abs(degrees) == 360) {
                        assertTrue((surface.pointAt(-0.5f, 0f) - surface.pointAt(0.5f, 0f)).length < 0.0001f)
                        assertEquals(width / Math.PI * kotlin.math.sign(degrees.toDouble()), surface.edgeDepth.toDouble(), 0.0001)
                    }
                }
            }
        }
    }

    @Test
    fun canPinchTheVisibleEdgeOfACurvedScreen() {
        val shape = CinemaSurface(3f, 1.7f, 100)
        val eye = Vector3(0f, 0f, 2f)
        val edgeX = shape.chordWidth * 0.49f
        val edge = Vector3(edgeX, 0.2f, shape.depthAt(edgeX))
        val hit = shape.hit(eye, (edge - eye).toNormalized())
        assertNotNull(hit)
        assertTrue((hit!! - edge).length < 0.001f)
        assertNull(shape.hit(eye, Vector3.Up))
    }

    @Test
    fun fullCylinderPicksNearestWallAndAcceptsOutwardRaysFromInside() {
        for (sign in listOf(-1, 1)) {
            val cylinder = CinemaSurface((2 * Math.PI).toFloat(), 1f, sign * 360)
            val center = Vector3(0f, 0f, sign.toFloat())
            assertEquals(1f, cylinder.hit(center, Vector3.Right)!!.x, 0.0001f)
            assertEquals(if (sign > 0) 2f else 0f, cylinder.hit(Vector3(0f, 0f, 3f), Vector3.Forward)!!.z, 0.0001f)
        }
    }

    @Test
    fun controlsShareTheAngledScreensCoordinateFrame() {
        val screen = Pose(Vector3(0.3f, 0.1f, -2f), Quaternion.fromAxisAngle(Vector3.Up, 35f))
        val shape = CinemaSurface(6f, 3.375f, 110)
        val bar = positionToolbar(screen, shape, 0.10f)
        val local = screen.inverse compose bar
        assertEquals(0f, local.translation.x, 0.001f)
        assertEquals(-0.24f, local.translation.y, 0.001f)
        assertTrue(local.translation.z > shape.depthAt(0.4f))
        assertTrue(Quaternion.angle(bar.rotation, screen.rotation) < 0.01f)
    }
}
