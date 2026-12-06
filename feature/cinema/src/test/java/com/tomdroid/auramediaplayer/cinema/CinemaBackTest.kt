package com.tomdroid.auramediaplayer.cinema

import org.junit.Assert.assertEquals
import org.junit.Test

class CinemaBackTest {
    @Test
    fun backRecallsOptionsAndSecondBackHidesThem() {
        assertEquals(CinemaBackAction.RECALL_OPTIONS, cinemaBackAction(awaitingCenter = false, recalled = false, interactive = false))
        assertEquals(CinemaBackAction.HIDE_CONTROLS, cinemaBackAction(awaitingCenter = false, recalled = true, interactive = true))
        assertEquals(CinemaBackAction.RECALL_OPTIONS, cinemaBackAction(awaitingCenter = false, recalled = true, interactive = false))
    }

    @Test
    fun backCancelsCenterBeforeHandlingThePanel() {
        assertEquals(CinemaBackAction.CANCEL_CENTER, cinemaBackAction(awaitingCenter = true, recalled = true, interactive = true))
    }
}
