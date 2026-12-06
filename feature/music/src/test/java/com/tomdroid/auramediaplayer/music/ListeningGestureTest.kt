package com.tomdroid.auramediaplayer.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningGestureTest {
    @Test fun dragStaysADragWhenItReturnsToTheStartingPoint() {
        val gesture = ListeningGesture(1f)
        assertEquals(1f, gesture.move(0f, beyondTapSlop = false), 0f)
        assertTrue(gesture.isTap)
        assertTrue(gesture.move(.22f, beyondTapSlop = true) > 1.4f)
        assertEquals(1f, gesture.move(0f, beyondTapSlop = false), 0f)
        assertFalse(gesture.isTap)
        assertTrue(ListeningGesture(1f).isTap)
    }

    @Test fun sidewaysMotionDoesNotChangeZoom() {
        val gesture = ListeningGesture(1.3f)
        assertEquals(1.3f, gesture.move(0f, beyondTapSlop = true), 0f)
        assertFalse(gesture.isTap)
        assertEquals(3f, gesture.move(1f, beyondTapSlop = true), 0f)
        assertEquals(.45f, gesture.move(-1f, beyondTapSlop = true), 0f)
    }
}
