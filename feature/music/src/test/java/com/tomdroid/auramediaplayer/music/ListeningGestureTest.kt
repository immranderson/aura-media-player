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
}
