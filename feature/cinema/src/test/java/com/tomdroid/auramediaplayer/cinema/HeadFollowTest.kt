package com.tomdroid.auramediaplayer.cinema

import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadFollowTest {
    private fun HeadFollow.frame(current: Pose, head: Pose, time: Long): Pose {
        observe(head)
        return step(time) { current } ?: current
    }

    @Test
    fun smallHeadMotionAndAnIsolatedTrackingSpikeLeaveTheScreenStill() {
        val follow = HeadFollow()
        val offset = Pose(Vector3(0.25f, 0f, -3f))
        follow.frame(offset, Pose.Identity, 0)
        repeat(240) { frame ->
            val sign = if (frame % 2 == 0) 1f else -1f
            val head = if (frame == 110) Pose(Vector3.Right, Quaternion.fromAxisAngle(Vector3.Up, 30f))
                else Pose(Vector3.Right * (sign * 0.004f), Quaternion.fromAxisAngle(Vector3.Up, sign * 0.5f))
            follow.observe(head)
            assertEquals(null, follow.step(frame * 16L) { error("Unexpected screen readback") })
        }
    }

    @Test
    fun aRestingHandDoesNotRenewTheControlsTimer() {
        val input = PointerActivity()
        assertTrue(input.moved(Vector3.Zero, 0))
        for (i in 1..200) assertFalse(input.moved(Vector3.Right * (i % 2 * 0.004f), i * 16L))
        assertTrue(input.moved(Vector3.Right * 0.04f, 3216))
        assertFalse(input.moved(null, 3232))
        assertTrue(input.moved(Vector3.Right * 0.04f, 4000))
    }

    @Test
    fun followsTranslationGraduallyThenSettlesIntoTheOriginalOffset() {
        val follow = HeadFollow()
        var screen = Pose(Vector3(0.4f, 0.1f, -1.8f))
        screen = follow.frame(screen, Pose.Identity, 0L)
        val viewer = Pose(Vector3(1f, 0f, 0f))
        for (frame in 1..8) screen = follow.frame(screen, viewer, frame * 16L)
        assertTrue(screen.translation.x in 0.47f..0.57f)
        for (frame in 9..160) screen = follow.frame(screen, viewer, frame * 16L)
        assertEquals(1.4f, screen.translation.x, 0.005f)
    }

    @Test
    fun turningWithTheScreenKeepsItsRelativeAngleAndDistance() {
        val follow = HeadFollow()
        val offset = Pose(Vector3(0.25f, 0f, -2f), Quaternion.fromAxisAngle(Vector3.Up, 10f))
        var screen = follow.frame(offset, Pose.Identity, 0L)
        val turned = Pose(rotation = Quaternion.fromAxisAngle(Vector3.Up, 90f))
        for (frame in 1..180) {
            screen = follow.frame(screen, turned, frame * 16L)
            assertEquals(offset.translation.length, screen.translation.length, 0.001f)
        }
        val relative = turned.inverse compose screen
        assertTrue(Pose.distance(offset, relative) < 0.005f)
        assertTrue(Quaternion.angle(offset.rotation, relative.rotation) < 0.3f)
    }

    @Test
    fun rebasingUsesTheSpotPickedAfterDragging() {
        val follow = HeadFollow()
        val head = Pose(Vector3(1f, 0f, 0f))
        val initial = Pose(Vector3(0f, 0f, -1f))
        follow.frame(initial, Pose.Identity, 0L)
        follow.rebase()
        val dragged = Pose(Vector3(2f, 0.5f, -3f))
        assertEquals(dragged, follow.frame(dragged, head, 100L))
        assertEquals(dragged, follow.frame(dragged, head, 200L))
    }

    @Test
    fun launchingWithARolledHeadKeepsTheScreenLevelAndOnTheSightline() {
        val head = Pose(Vector3(1f, 0.5f, 2f),
            Quaternion.fromAxisAngle(Vector3.Up, 43f) * Quaternion.fromAxisAngle(Vector3.Right, 25f) *
                Quaternion.fromAxisAngle(Vector3.Forward, 70f))
        val screen = centeredCinemaPose(head)
        assertTrue((screen.translation - head.translation - head.forward * CINEMA_VIEW_DISTANCE).length < 0.0001f)
        assertEquals(0f, screen.right.y, 0.0001f)
        assertTrue((screen.backward dot -head.forward) > 0.999f)
    }

    @Test
    fun transientTrackingDuringFilePickerReturnCannotSetTheLaunchPose() {
        val placement = LaunchPlacement()
        assertFalse(placement.settled(Pose.Identity, 100L))
        val correct = Pose(Vector3(1f, 0f, 0f), Quaternion.fromAxisAngle(Vector3.Up, 60f))
        assertFalse(placement.settled(correct, 200L))
        assertFalse(placement.settled(correct, 300L))
        assertTrue(placement.settled(correct, 430L))
        placement.reset()
        assertFalse(placement.settled(null, 1500L))
        assertFalse(placement.settled(correct, 1700L))
        assertTrue(placement.settled(correct, 2000L))
    }

    @Test
    fun followAcceleratesThenSettlesAcrossFrameRatesAndStaleReadback() {
        fun positions(interval: Long): List<Float> {
            val follow = HeadFollow()
            val start = Pose(Vector3(0f, 0f, -1.5f))
            follow.frame(start, Pose.Identity, 0)
            val target = Pose(Vector3(1f, 0f, 0f))
            repeat(2) { follow.observe(target) }
            return (1..(480 / interval).toInt()).map {
                follow.step(interval * it) { start }!!.translation.x
            }
        }
        val fast = positions(8)
        val slow = positions(32)
        assertTrue(fast[3] - fast[2] > fast[0])
        assertTrue(fast.zipWithNext().all { (a, b) -> b >= a && b <= 1f })
        assertEquals(fast.last(), slow.last(), 0.001f)
    }
}
