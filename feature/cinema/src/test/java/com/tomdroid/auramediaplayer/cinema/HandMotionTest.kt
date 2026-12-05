package com.tomdroid.auramediaplayer.cinema

import com.tomdroid.auramediaplayer.spatial.smoothingFraction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HandMotionTest {
    @Test
    fun motionStartsContinuouslyAtTheEdgeOfTheDeadZone() {
        assertEquals(0f, afterDeadZone(0.024f, 0.024f), 0f)
        assertEquals(0.001f, afterDeadZone(0.025f, 0.024f), 0.00001f)
        assertEquals(-0.001f, afterDeadZone(-0.025f, 0.024f), 0.00001f)
    }

    @Test
    fun normalFramesEaseTowardTheTargetWithoutOvershooting() {
        val normalFrame = smoothingFraction(16L, 48f)
        assertTrue(normalFrame in 0.1f..0.4f)
        assertEquals(0.5f, smoothingFraction(48L, 48f), 0.00001f)
        assertEquals(0f, smoothingFraction(0L, 48f), 0f)
        assertTrue(smoothingFraction(1000L, 48f) < 1f)
    }
}
