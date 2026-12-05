package com.tomdroid.auramediaplayer.cinema

import androidx.xr.arcore.HandJointType
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenAdjustmentTest {
    private class Screen : GestureScreen {
        override var pinned = false
        override val pinning = false
        override var scale = 1f
        override var verticalCurve = 0
        override var curve = 0
        override val curveAvailable = true
        override val widthInMeters get() = 1.3f * scale
        override val heightInMeters get() = 0.8f * scale
        val native = mutableMapOf<PalmSide, GrabRegion>()
        override fun nativePinch(side: PalmSide) = native[side]?.let { NativePinch(it, gaze, positions[side], rayDrag) }
        val positions = mutableMapOf<PalmSide, Vector3>()
        var gaze = false
        var rayDrag: Vector3? = null
        override fun cancelNativePinches() = native.clear()
        var staleReadback = false
        var screenPose = Pose(Vector3(0f, 0f, -1.5f))
        var held = false
        var hit = true
        var pivot = Vector3.Zero
        override fun localContact(eye: Vector3, hand: Vector3, region: GrabRegion) = pivot
        override fun pose() = if (staleReadback) Pose(Vector3(0f, 0f, -1.5f)) else screenPose
        override fun grabRegion(side: PalmSide, eye: Vector3, point: Vector3) = when {
            !hit -> null
            point.y > 0.08f -> GrabRegion.TOP
            point.y < -0.08f -> GrabRegion.BOTTOM
            else -> GrabRegion.VIDEO
        }
        override fun setGrabbing(active: Boolean, first: GrabRegion?, second: GrabRegion?) { held = active }
        override fun placeAt(pose: Pose) { screenPose = pose }
        override fun resize(targetScale: Float) { scale = targetScale }
        override fun bendVertically(degrees: Int) { verticalCurve = degrees }
        override fun bend(degrees: Int) { curve = degrees }
    }

    private val screen = Screen()
    private val adjustment = ScreenAdjustment()
    private var time = 0L

    private fun pinch(x: Float, depth: Float = -0.45f, rotation: Quaternion = Quaternion.Identity, y: Float = 0f, gap: Float = 0.01f): Joints {
        val pose = Pose(Vector3(x, y, depth), rotation)
        return mapOf(HandJointType.THUMB_TIP to Pose(pose.translation + Vector3(gap, 0f, 0f)), HandJointType.INDEX_TIP to pose, HandJointType.PALM to pose)
    }

    private fun frame(left: Joints = emptyMap(), right: Joints = emptyMap()) {
        time += 16
        adjustment.update(left, right, { it }, Pose.Identity, screen, time)
    }

    @Test
    fun fingertipOcclusionWhileClosingDoesNotRequireOpeningTheHandAgain() {
        for (side in PalmSide.entries) {
            fun sample(joints: Joints) = if (side == PalmSide.LEFT) frame(left = joints) else frame(right = joints)
            sample(pinch(0f, gap = 0.045f))
            repeat(3) { frame() }
            repeat(5) { sample(pinch(0f)) }
            assertTrue(screen.held)
            sample(pinch(0f, gap = 0.045f))
            repeat(12) { frame() }
            repeat(5) { sample(pinch(0f)) }
            assertFalse(screen.held)
        }
    }

    @Test
    fun eitherHandCanDeliberatelyPinchAndMoveOrRotateAroundAnyAxis() {
        for (leftHand in listOf(true, false)) {
            for (axis in listOf(Vector3.Up, Vector3.Right, Vector3.Forward)) {
                fun move(hand: Joints) = if (leftHand) frame(left = hand) else frame(right = hand)
                val start = screen.pose()
                move(pinch(0f, gap = 0.045f))
                repeat(5) { move(pinch(0f)) }
                assertTrue(screen.held)
                repeat(16) { move(pinch(0.1f, rotation = Quaternion.fromAxisAngle(axis, 40f))) }
                assertTrue(screen.pose().translation.x - start.translation.x > 0.1f)
                assertTrue(Quaternion.angle(start.rotation, screen.pose().rotation) > 25f)
                move(pinch(0.1f, gap = 0.045f))
                assertFalse(screen.held)
            }
        }
    }

    @Test
    fun bodyPinchesResizeAndRemainingHandCanCarryTheScreenBeyondItsEdge() {
        frame(pinch(-0.1f, gap = 0.045f), pinch(0.1f, gap = 0.045f))
        repeat(5) { frame(pinch(-0.1f), pinch(0.1f)) }
        repeat(20) { frame(pinch(-0.18f), pinch(0.18f)) }
        assertTrue(screen.scale > 1.3f)
        assertEquals(0, screen.curve)
        screen.hit = false
        val start = screen.pose()
        frame(left = pinch(-0.18f, gap = 0.045f), right = pinch(0.18f))
        assertEquals(start, screen.pose())
        repeat(20) { frame(right = pinch(0.28f)) }
        assertTrue(screen.pose().translation.x > start.translation.x + 0.1f)
    }

    @Test
    fun spreadIgnoresAnIsolatedSpikeAndEasesTowardsASustainedChange() {
        val zoom = SpreadZoom(.24f, 1f, 0L)
        assertEquals(1f, zoom.sample(.46f, 16L), .001f)
        assertEquals(1f, zoom.sample(.24f, 32L), .001f)
        assertEquals(1f, zoom.sample(.24f, 48L), .001f)
        assertEquals(1f, zoom.sample(.40f, 64L), .001f)
        assertTrue(zoom.sample(.40f, 80L) in 1f..1.18f)
        var settled = 1f
        repeat(30) { frame -> settled = zoom.sample(.40f, 96L + frame * 16L) }
        assertTrue(settled in 1.59f..1.64f)
    }

    @Test
    fun secondHandCannotStealARightHandMovieDragAndStationaryOriginCanPointToMove() {
        screen.native[PalmSide.RIGHT] = GrabRegion.VIDEO
        screen.positions[PalmSide.RIGHT] = Vector3(0.1f, 0f, -0.45f)
        frame()
        screen.native[PalmSide.LEFT] = GrabRegion.UPPER_LEFT
        screen.positions[PalmSide.LEFT] = Vector3(-0.1f, 0f, -0.45f)
        screen.rayDrag = Vector3(0.22f, 0.06f, 0f)
        repeat(24) { frame() }
        assertTrue(screen.screenPose.translation.x > 0.20f)
        assertTrue(screen.screenPose.translation.y > 0.05f)
        assertEquals(1f, screen.scale, 0f)
    }

    @Test
    fun middleHandlesBendOnlyTheirOwnAxis() {
        for (region in listOf(GrabRegion.CURVE_LEFT, GrabRegion.CURVE, GrabRegion.CURVE_TOP, GrabRegion.CURVE_BOTTOM)) {
            screen.native[PalmSide.LEFT] = region
            frame(left = pinch(0f))
            repeat(25) { frame(left = pinch(0f, y = -0.10f)) }
            if (region.verticalCurve) {
                assertTrue(screen.verticalCurve < -30)
                assertEquals(0, screen.curve)
            } else {
                assertTrue(screen.curve < -30)
                assertEquals(0, screen.verticalCurve)
            }
            screen.native.clear()
            frame()
            screen.curve = 0
            screen.verticalCurve = 0
        }
    }

    @Test
    fun hoveringBriefContactAndAlreadyClosedTrackingCannotGrab() {
        val start = screen.pose()
        repeat(15) { frame(right = pinch(it * 0.01f)) }
        repeat(15) { frame(right = pinch(it * 0.01f, gap = 0.04f)) }
        repeat(2) { frame(right = pinch(0f)) }
        repeat(15) { frame(right = pinch(it * 0.02f, gap = 0.033f)) }
        assertFalse(screen.held)
        assertEquals(start, screen.pose())
    }

    @Test
    fun aPinchStartedOutsideCannotCatchTheVideoAndReleaseStopsMotion() {
        frame(right = pinch(0f, gap = 0.04f))
        screen.hit = false
        repeat(6) { frame(right = pinch(0f)) }
        screen.hit = true
        repeat(12) { frame(right = pinch(0.1f)) }
        assertFalse(screen.held)
        frame(right = pinch(0f, gap = 0.04f))
        repeat(6) { frame(right = pinch(0f)) }
        repeat(18) { frame(right = pinch(0.2f)) }
        val placed = screen.pose()
        repeat(18) { frame(right = pinch(0.2f + it * 0.01f, gap = 0.031f)) }
        assertFalse(screen.held)
        assertEquals(placed, screen.pose())
    }

    @Test
    fun lateNativeEdgeHitCannotStealAMovieDrag() {
        frame(right = pinch(0f, gap = 0.045f))
        repeat(5) { frame(right = pinch(0f)) }
        screen.native[PalmSide.RIGHT] = GrabRegion.UPPER_RIGHT
        frame(right = pinch(0f))
        repeat(20) { frame(right = pinch(0.12f)) }
        assertTrue(screen.screenPose.translation.x > 0.1f)
        assertEquals(1f, screen.scale, 0f)
    }

    @Test
    fun noisyHoldSettlesEvenIfTheCompositorReturnsAStalePose() {
        screen.staleReadback = true
        frame(right = pinch(0f, gap = 0.04f))
        repeat(6) { frame(right = pinch(0f)) }
        repeat(40) { frame(right = pinch(0.12f)) }
        val settled = screen.screenPose.translation.x
        assertTrue(settled > 0.23f)
        repeat(30) { index ->
            frame(right = pinch(0.12f + if (index % 2 == 0) 0.0015f else -0.0015f))
            assertEquals(settled, screen.screenPose.translation.x, 0.005f)
        }
    }

    @Test
    fun losingOneTrackedHandDuringAPairCannotTurnIntoADrag() {
        frame(pinch(-0.1f, gap = 0.04f), pinch(0.1f, gap = 0.04f))
        repeat(6) { frame(pinch(-0.1f), pinch(0.1f)) }
        assertTrue(screen.held)
        val before = screen.pose()
        repeat(12) { frame(right = pinch(0.1f + it * 0.02f)) }
        assertFalse(screen.held)
        assertEquals(before, screen.pose())
    }

    @Test
    fun nativeCornerPressResizesAndReleasesEvenWhenFingerDistanceIsAmbiguous() {
        screen.native[PalmSide.RIGHT] = GrabRegion.UPPER_RIGHT
        frame(right = pinch(0f, gap = 0.025f))
        assertTrue(screen.held)
        repeat(25) { frame(right = pinch(0.1f, y = 0.05f, gap = 0.025f)) }
        assertTrue(screen.scale > 1.15f)
        val opposite = screen.pose().transformPoint(screen.oppositeEdge(GrabRegion.UPPER_RIGHT))
        assertEquals(-0.65f, opposite.x, 0.0001f)
        assertEquals(-0.4f, opposite.y, 0.0001f)
        screen.native.clear()
        val placed = screen.scale
        repeat(8) { frame(right = pinch(0.25f, gap = 0.014f)) }
        assertFalse(screen.held)
        assertEquals(placed, screen.scale, 0f)
    }

    @Test
    fun rightEdgeCurveControlWorksWithOneHandAndAPinnedScreen() {
        screen.pinned = true
        screen.native[PalmSide.LEFT] = GrabRegion.CURVE
        frame(left = pinch(0.1f))
        repeat(24) { frame(left = pinch(0.1f, y = 0.14f)) }
        assertTrue(screen.curve > 65)
        repeat(45) { frame(left = pinch(0.1f, y = -0.12f)) }
        assertTrue(screen.curve < 0)
        assertEquals(1f, screen.scale, 0f)
    }

    @Test
    fun briefMissingSampleFreezesThenResumesTheOriginalMovieDrag() {
        frame(pinch(-0.1f, gap = 0.04f), pinch(0.1f, gap = 0.04f))
        repeat(6) { frame(pinch(-0.1f), pinch(0.1f)) }
        repeat(3) { frame(right = pinch(0.16f)) }
        assertTrue(screen.held)
        repeat(20) { frame(pinch(-0.16f), pinch(0.16f)) }
        assertTrue(screen.scale > 1.1f)
    }

    @Test
    fun capturedRayResizesACornerWhileTheHandOriginIsStationary() {
        screen.native[PalmSide.LEFT] = GrabRegion.LOWER_LEFT
        frame(left = pinch(0f, gap = 0.025f))
        screen.rayDrag = dragOnPlane(Vector3(0f, 0f, 1f), Vector3(-0.8f, -0.6f, -1f), Vector3(-0.5f, -0.4f, 0f))
        repeat(35) { frame(left = pinch(0f, gap = 0.025f)) }
        assertTrue(screen.scale > 1.2f)
        assertEquals(0, screen.curve)
    }

    @Test
    fun leftNativePressWorksWithoutAnyFingertipsAndStopsOnRelease() {
        screen.native[PalmSide.LEFT] = GrabRegion.VIDEO
        screen.positions[PalmSide.LEFT] = Vector3(-0.12f, 0f, -0.45f)
        frame()
        assertTrue(screen.held)
        screen.positions[PalmSide.LEFT] = Vector3(-0.02f, 0f, -0.45f)
        repeat(25) { frame() }
        assertTrue(screen.screenPose.translation.x > 0.15f)
        screen.native.clear()
        val placed = screen.screenPose
        frame()
        assertFalse(screen.held)
        assertEquals(placed, screen.screenPose)
    }

    @Test
    fun turningTheWristKeepsTheGrabbedSpotInPlace() {
        screen.pivot = Vector3(0.45f, 0.18f, 0f)
        val held = screen.pose().transformPoint(screen.pivot)
        frame(left = pinch(0f, gap = 0.04f))
        repeat(6) { frame(left = pinch(0f)) }
        repeat(50) { frame(left = pinch(0f, rotation = Quaternion.fromAxisAngle(Vector3.Up, 40f))) }
        assertTrue(Quaternion.angle(Quaternion.Identity, screen.pose().rotation) > 30f)
        assertTrue((held - screen.pose().transformPoint(screen.pivot)).length < 0.02f)
    }

    @Test
    fun changingBetweenGazeAndRecoveredFingertipsCannotTeleportTheScreen() {
        screen.native[PalmSide.LEFT] = GrabRegion.VIDEO
        screen.gaze = true
        screen.positions[PalmSide.LEFT] = Vector3(0.6f, 0f, -1.5f)
        val start = screen.screenPose
        repeat(5) { frame(left = pinch(-0.1f)) }
        repeat(15) { frame() }
        repeat(15) { frame(left = pinch(-0.15f, rotation = Quaternion.fromAxisAngle(Vector3.Up, 35f))) }
        assertTrue(screen.held)
        assertEquals(start, screen.screenPose)
    }

    @Test
    fun isolatedPositionAndRotationSpikeCannotMoveTheGrabbedScreen() {
        frame(left = pinch(0f, gap = 0.045f))
        repeat(6) { frame(left = pinch(0f)) }
        val start = screen.screenPose
        frame(left = pinch(0.12f, rotation = Quaternion.fromAxisAngle(Vector3.Up, 60f)))
        assertEquals(start, screen.screenPose)
        repeat(6) { frame(left = pinch(0f)) }
        assertEquals(start, screen.screenPose)
    }

    @Test
    fun aSmallDeliberateLeftHandAdjustmentMovesSmoothly() {
        frame(left = pinch(0f, gap = 0.045f))
        repeat(6) { frame(left = pinch(0f)) }
        var previous = screen.screenPose.translation.x
        repeat(35) {
            frame(left = pinch(0.014f))
            val position = screen.screenPose.translation.x
            assertTrue(position >= previous && position - previous < 0.005f)
            previous = position
        }
        assertTrue(previous > 0.01f)
    }

    @Test
    fun twoNativeHandPointersCanResizeWhenJointTrackingDropsOut() {
        screen.native[PalmSide.LEFT] = GrabRegion.UPPER_LEFT
        screen.native[PalmSide.RIGHT] = GrabRegion.UPPER_RIGHT
        screen.positions[PalmSide.LEFT] = Vector3(-0.1f, 0f, -0.45f)
        screen.positions[PalmSide.RIGHT] = Vector3(0.1f, 0f, -0.45f)
        frame()
        screen.positions[PalmSide.LEFT] = Vector3(-0.18f, 0f, -0.45f)
        screen.positions[PalmSide.RIGHT] = Vector3(0.18f, 0f, -0.45f)
        repeat(25) { frame() }
        assertTrue(screen.scale > 1.6f)
        assertEquals(Vector3(0f, 0f, -1.5f), screen.screenPose.translation)
    }

    @Test
    fun closedLeftHandWinsAnUnlabelledPinchEvenWhenTheRightIsAlignedWithGaze() {
        assertEquals(PalmSide.LEFT, defaultPinchSide(0.012f, 0.06f,
            Vector3(-0.2f, 0f, -0.45f), Vector3(0f, 0f, -0.45f), Vector3.Zero, Vector3.Forward))
    }
}
