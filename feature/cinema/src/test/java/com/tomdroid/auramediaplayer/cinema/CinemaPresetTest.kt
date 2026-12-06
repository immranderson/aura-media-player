package com.tomdroid.auramediaplayer.cinema

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CinemaPresetTest {
    @Test
    fun updatingTheDefaultKeepsItsIdentityAndDeletingItClearsTheDefault() {
        val original = CinemaPreset("Weekend", CinemaShape(1.5f, 35, 0))
        var state = reducePresets(CinemaPresetState(emptyList()), CinemaPresetIntent.Save(original))
        state = reducePresets(state, CinemaPresetIntent.SetDefault(original.id))
        val updated = original.copy(name = "Evening", seat = CinemaSeat(SeatRow.BACK))
        state = reducePresets(state, CinemaPresetIntent.Update(updated))
        assertEquals(updated, state.defaultPreset)
        state = reducePresets(state, CinemaPresetIntent.Delete(original.id))
        assertEquals(emptyList<CinemaPreset>(), state.presets)
        assertNull(state.defaultId)
    }

    @Test
    fun updatingAPresetCannotOverwriteAnotherPresetByName() {
        val first = CinemaPreset("Weekend", CinemaShape(1.5f, 35, 0))
        val second = CinemaPreset("Morning", CinemaShape(1f, 0, 0))
        val initial = CinemaPresetState(listOf(first, second))
        assertEquals(initial, reducePresets(initial, CinemaPresetIntent.Update(second.copy(name = " weekend "))))
    }

    @Test
    fun fourSavedSetupsCanUseThreeQuickSlotsAndAnIndependentDefault() {
        val presets = (1..4).map { CinemaPreset("Setup $it", CinemaShape(1f, 30 * it, 0)) }
        val saved = presets.fold(CinemaPresetState(emptyList())) { state, preset ->
            reducePresets(state, CinemaPresetIntent.Save(preset))
        }
        assertEquals(presets, saved.presets)
        assertEquals(presets.take(3), saved.quickPresets)
        val default = reducePresets(saved, CinemaPresetIntent.SetDefault(presets.last().id))
        val unpinned = reducePresets(default, CinemaPresetIntent.ToggleQuick(presets.first().id))
        val repinned = reducePresets(unpinned, CinemaPresetIntent.ToggleQuick(presets.last().id))
        assertEquals(presets.drop(1), repinned.quickPresets)
        assertEquals(presets.last(), repinned.defaultPreset)
    }
}
