package com.tomdroid.auramediaplayer.cinema

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PalmDwellTest {
    @Test
    fun continuousHoldTogglesOnceAndRequiresLookAway() {
        val dwell = PalmDwell()
        assertFalse(dwell.update(PalmSide.LEFT, 0, 1000))
        assertFalse(dwell.update(PalmSide.LEFT, 999, 1000))
        assertTrue(dwell.update(PalmSide.LEFT, 1000, 1000))
        assertFalse(dwell.update(PalmSide.LEFT, 2000, 1000))
        assertFalse(dwell.update(null, 2050, 1000))
        assertFalse(dwell.update(PalmSide.LEFT, 2100, 1000))
        assertFalse(dwell.update(null, 3000, 1000))
        assertFalse(dwell.update(null, 3300, 1000))
        assertFalse(dwell.update(PalmSide.RIGHT, 3500, 1000))
        assertTrue(dwell.update(PalmSide.RIGHT, 4500, 1000))
    }

    @Test
    fun switchingHandsRestartsTheHoldAndSettingChangesTakeEffect() {
        val dwell = PalmDwell()
        assertFalse(dwell.update(PalmSide.LEFT, 0, 1000))
        assertFalse(dwell.update(PalmSide.RIGHT, 800, 1000))
        assertFalse(dwell.update(PalmSide.RIGHT, 1200, 500))
        assertTrue(dwell.update(PalmSide.RIGHT, 1300, 500))
    }
}
