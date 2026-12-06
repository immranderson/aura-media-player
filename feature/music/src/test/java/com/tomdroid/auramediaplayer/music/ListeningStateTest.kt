package com.tomdroid.auramediaplayer.music

import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningStateTest {
    private val home = ListeningCapabilities(hasSession = true, fullSpaceAvailable = false, spatialUi = false)

    @Test fun backShowsHiddenControlsThenExitsFullSpace() {
        val entered = reduceListening(ListeningState(), ListeningIntent.ShowListening(home))
        assertEquals(listOf(ListeningEffect.REQUEST_FULL_SPACE), entered.effects)
        val hidden = reduceListening(entered.state, ListeningIntent.HideControls).state
        assertFalse(hidden.presentation.controlsVisible)

        val restored = reduceListening(hidden, ListeningIntent.Back(fullSpaceActive = true))
        assertTrue(restored.state.presentation.controlsVisible)
        assertTrue(restored.state.presentation.fullSpace)
        assertEquals(listOf(ListeningEffect.RECENTER_CONTROLS), restored.effects)

        val exited = reduceListening(restored.state, ListeningIntent.Back(fullSpaceActive = true))
        assertFalse(exited.state.presentation.fullSpace)
        assertEquals(listOf(ListeningEffect.REQUEST_HOME_SPACE), exited.effects)
    }

    @Test fun returningToVideoPreservesFullSpaceIfCinemaWasAlreadyThere() {
        val fullSpace = home.copy(fullSpaceAvailable = true, spatialUi = true)
        val entered = reduceListening(ListeningState(), ListeningIntent.ShowListening(fullSpace))
        assertTrue(entered.effects.isEmpty())
        val opened = reduceListening(entered.state, ListeningIntent.OpenVideo)
        assertEquals(listOf(ListeningEffect.OPEN_VIDEO), opened.effects)
    }

    @Test fun pinchDismissesAndRecallsControlsWithoutLeavingTheScene() {
        val entered = reduceListening(ListeningState(), ListeningIntent.ShowListening(home)).state
        val hidden = reduceListening(entered, ListeningIntent.ToggleControls)
        assertFalse(hidden.state.presentation.controlsVisible)
        assertTrue(hidden.effects.isEmpty())
        val shown = reduceListening(hidden.state, ListeningIntent.ToggleControls)
        assertEquals(entered, shown.state)
        assertEquals(listOf(ListeningEffect.RECENTER_CONTROLS), shown.effects)
    }

    @Test fun savingRoomUsesCommittedPlacementsAndIgnoresCallbacksFromOldLayout() {
        val pose = Pose(Vector3(.3f, 0f, -.7f))
        val start = ListeningState()
        val placed = reduceListening(start, ListeningIntent.Place(1, start.layoutRevision, pose)).state
        val saved = reduceListening(placed, ListeningIntent.SaveLayout(" My layout ")).state
        val layout = saved.layouts.single()
        assertEquals("My layout", layout.name)
        assertEquals(mapOf(1 to pose), layout.poses)

        val loaded = reduceListening(saved, ListeningIntent.LoadLayout(layout)).state
        val stale = reduceListening(loaded, ListeningIntent.Place(1, start.layoutRevision, Pose.Identity)).state
        assertEquals(loaded, stale)
        val removed = reduceListening(loaded, ListeningIntent.Remove(1)).state
        assertTrue(removed.placements.isEmpty())
        assertEquals(layout, removed.layouts.single())
    }
}
