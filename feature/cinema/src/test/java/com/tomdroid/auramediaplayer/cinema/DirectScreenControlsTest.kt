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
    fun largerGripsRemainSeparateAtDifferentSeatsAndCurvatures() {
        val reference = HandleLayout(CinemaSurface(2f, 1.2f, 0), 1.5f)
        val farther = HandleLayout(CinemaSurface(4f, 2.4f, 0, 3f), 3f)
        assertEquals(reference.scale(GrabRegion.UPPER_RIGHT) / (1.5f - reference.center(GrabRegion.UPPER_RIGHT).z),
            farther.scale(GrabRegion.UPPER_RIGHT) / (3f - farther.center(GrabRegion.UPPER_RIGHT).z), .001f)
        assertTrue(reference.scale(GrabRegion.UPPER_RIGHT) * GrabRegion.UPPER_RIGHT.handleWidth > .14f)
        for (width in listOf(.38f, 1.15f, 3f)) {
            for (bend in listOf(-180, 0, 95, 360)) {
                val grips = HandleLayout(CinemaSurface(width, width * .56f, bend, verticalDegrees = 35), 1.5f)
                val regions = GrabRegion.entries.filter { it.painted }
                for ((i, a) in regions.withIndex()) for (b in regions.drop(i + 1)) {
                    fun project(r: GrabRegion) = 1f / (1.5f - grips.center(r).z)
                    val delta = grips.center(a) * project(a) - grips.center(b) * project(b)
                    val sa = grips.scale(a) * project(a)
                    val sb = grips.scale(b) * project(b)
                    assertTrue("Hit rectangles overlap for $a and $b at $bend degrees",
                        kotlin.math.abs(delta.x) > (a.handleWidth * sa + b.handleWidth * sb) / 2 ||
                        kotlin.math.abs(delta.y) > (a.handleHeight * sa + b.handleHeight * sb) / 2)
                }
            }
        }
    }

    @Test
    fun aSmallAimShiftAtPinchTimeKeepsTheHighlightedHandle() {
        val handles = HandleLayout(CinemaSurface(1.15f, 0.65f, 75), 1.5f)
        val eye = Vector3(0f, 0f, 1.5f)
        val edge = handles.center(GrabRegion.CURVE)
        val near = edge + Vector3((GrabRegion.CURVE.handleWidth / 2 + 0.009f) * handles.scale(GrabRegion.CURVE), 0f, 0f)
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
    fun toolbarUsesTheViewerFrameAndKeepsAConstantReach() {
        val head = Pose(Vector3(.3f, .1f, -2f), Quaternion.fromAxisAngle(Vector3.Up, 35f))
        val local = head.inverse compose playbackDockPose(head, .3f, false)
        assertEquals(0f, local.translation.x, .001f)
        assertEquals(-.27f, local.translation.y, .001f)
        assertEquals(-1.05f, local.translation.z, .001f)
        assertTrue(Quaternion.angle(local.rotation, Quaternion.Identity) < .01f)
    }

    @Test
    fun flatPlatesClearTheMovieAcrossTheirVisibleArea() {
        val eye = Vector3(0f, 0f, 1.5f)
        for ((horizontal, vertical) in listOf(0 to 0, 100 to 65, -160 to -65, 240 to 100)) {
            val shape = CinemaSurface(1.6f, .90f, horizontal, verticalDegrees = vertical)
            val handles = HandleLayout(shape, eye.z)
            for (region in GrabRegion.entries.filter { it.painted }) {
                val center = handles.center(region)
                if (horizontal == 0 && vertical == 0) assertEquals(GRIP_CLEARANCE, center.z, 1e-5f)
                for (u in listOf(-.5f, 0f, .5f)) for (v in listOf(-.5f, 0f, .5f)) {
                    val point = center + Vector3(u * region.handleWidth, v * region.handleHeight, 0f) * handles.scale(region)
                    for (eyeX in listOf(-.036f, .036f)) {
                        val pupil = Vector3(eyeX, 0f, eye.z)
                        val hit = shape.hit(pupil, point - pupil) ?: continue
                        assertTrue("Movie intersects $region at $horizontal/$vertical for eye $eyeX", point.z > hit.z)
                    }
                }
            }
        }
    }
}
