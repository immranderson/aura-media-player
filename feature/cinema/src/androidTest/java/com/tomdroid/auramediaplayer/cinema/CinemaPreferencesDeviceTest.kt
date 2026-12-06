package com.tomdroid.auramediaplayer.cinema

import android.content.Context
import android.content.ContextWrapper
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CinemaPreferencesDeviceTest {
    @Test
    fun namedPresetsAndQuickSlotsRestoreAcrossInstances() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "presets-test-" + UUID.randomUUID()
        val context = object : ContextWrapper(app) {
            override fun getSharedPreferences(ignored: String, mode: Int) = app.getSharedPreferences(name, mode)
        }
        try {
            val depth = CinemaPresetDepth(true, .42f, DepthSynthesis.EDGE_AWARE, DepthModel.MIDAS)
            val preset = CinemaPreset("Evening", CinemaShape(1.7f, 35, -20), depth = depth)
            val saved = CinemaPresetState(listOf(preset), preset.id, listOf(preset.id))
            CinemaPresetRepository(context).save(saved)
            assertEquals(saved, CinemaPresetRepository(context).load())
            val default = checkNotNull(CinemaPresetRepository(context).load().defaultPreset)
            val restored = CinemaPreferences(context).restore("first-movie", default)
            assertEquals(depth, restored.presetDepth)
            assertEquals(preset.shape, restored.placement?.shape)
            assertEquals(depth, CinemaPreferences(context).restore("first-movie", null).presetDepth)
            assertEquals(.35f, CinemaPreferences(context).restore("second-movie", null).depthStrength, 0f)
            assertEquals(DepthModel.ZIP_DEPTH, CinemaPreferences(context).restore("second-movie", null).depthModel)
            CinemaPreferences(context).saveDepthModel("second-movie", DepthModel.MIDAS)
            assertEquals(DepthModel.MIDAS, CinemaPreferences(context).restore("second-movie", null).depthModel)
        } finally {
            app.deleteSharedPreferences(name)
        }
    }

    @Test
    fun aSavedMovieLayoutWinsOverTheDefaultAndPreservesLegacyCurvature() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val uri = "test:" + UUID.randomUUID()
        val store = context.getSharedPreferences("cinema", Context.MODE_PRIVATE)
        val startFollow = store.getBoolean("follow", false)
        try {
            store.edit {
                putFloat("scale:$uri", 2f)
                putInt("horizontal:$uri", 87)
                putInt("vertical:$uri", -24)
            }
            val default = CinemaPreset("Default", CinemaShape(2.8f, 46, 0), audio = CinemaAudioMode.SURROUND)
            val legacy = CinemaPreferences(context).restore(uri, default)
            assertEquals(CinemaPlacement(CinemaShape(2f, 87, -24), CinemaSeat()), legacy.placement)
            assertEquals(CinemaAudioMode.DEVICE, legacy.audio)

            val profile = TheaterProfile.IMAX
            val layout = CinemaPlacement(profile.shape(1.15f), profile.seat, profile)
            CinemaPreferences(context).saveLayout(uri, layout, CinemaAudioMode.SCREEN, false)
            val restored = CinemaPreferences(context).restore(uri, default)
            assertEquals(layout, restored.placement)
            assertEquals(CinemaAudioMode.SCREEN, restored.audio)
        } finally {
            store.edit {
                for (name in listOf("scale", "horizontal", "vertical", "row", "column", "profile", "audio")) {
                    remove("$name:$uri")
                }
                putBoolean("follow", startFollow)
            }
        }
    }
}
