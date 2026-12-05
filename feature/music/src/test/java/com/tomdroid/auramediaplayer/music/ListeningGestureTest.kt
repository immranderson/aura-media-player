package com.tomdroid.auramediaplayer.music

import androidx.xr.runtime.math.Vector3
import org.junit.Assert.*
import org.junit.Test

class ListeningGestureTest {
    @Test fun dragZoomIsLatchedThroughReleaseAndNoiseStaysATap() {
        val gesture = ListeningGesture()
        gesture.start(Vector3.Zero, Vector3.Forward, 1f)
        assertEquals(1f, gesture.move(Vector3.Zero, Vector3(.001f, .002f, -1f)), 0f)
        assertTrue(gesture.isTap)
        assertTrue(gesture.move(Vector3.Zero, Vector3(0f, .22f, -1f)) > 1.4f)
        gesture.move(Vector3.Zero, Vector3.Forward)
        assertFalse(gesture.isTap)
        gesture.start(Vector3.Zero, Vector3.Forward, 1f)
        assertTrue(gesture.isTap)
    }

    @Test fun lookingAroundOrPullingBackWithAPinchDoesNotWarpTheTunnel() {
        val gesture = ListeningGesture()
        gesture.start(Vector3.Zero, Vector3.Forward, 1f, fromHand = true)
        assertEquals(1f, gesture.move(Vector3(.12f, .01f, .26f), Vector3(.2f, .2f, -.75f)), 0f)
        assertTrue(gesture.isTap)
        val moved = gesture.move(Vector3(.1f, .12f, .25f), Vector3.Forward)
        assertTrue(moved > 1.2f)
        assertFalse(gesture.isTap)
    }
}
