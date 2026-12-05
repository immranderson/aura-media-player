package com.tomdroid.auramediaplayer.cinema

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CinemaPreferences @Inject constructor(@ApplicationContext context: Context) {
    private val store = context.getSharedPreferences("cinema", Context.MODE_PRIVATE)

    internal fun restore(uri: String?, default: CinemaPreset?): CinemaConfiguration {
        if (uri == null) return CinemaConfiguration()
        val saved = hasSavedShape(uri)
        val placement = if (saved) {
            val profile = TheaterProfile.entries.firstOrNull { it.name == store.getString("profile:$uri", null) }
            CinemaPlacement(shape(uri), seat(uri), profile)
        } else default?.let { CinemaPlacement(it.shape, it.seat) }
        val defaultAudio = default?.audio?.takeUnless { saved } ?: CinemaAudioMode.DEVICE
        val audio = audioMode(uri, defaultAudio)
        if (!saved && placement != null) store.edit {
            writePlacement(uri, placement)
            putString("audio:$uri", audio.name)
        }
        val synthesis = DepthSynthesis.entries.firstOrNull { it.name == store.getString("depth_synthesis:$uri", null) }
            ?: DepthSynthesis.SMOOTH
        return CinemaConfiguration(placement, audio, generatedDepth(uri), synthesis)
    }

    private fun hasSavedShape(uri: String): Boolean = store.contains("scale:$uri")

    private fun shape(uri: String): CinemaShape = CinemaShape(
        store.getFloat("scale:$uri", 1f).takeIf { it.isFinite() && it > 0f } ?: 1f,
        store.getInt("horizontal:$uri", 0),
        store.getInt("vertical:$uri", 0),
    )

    private fun seat(uri: String) = CinemaSeat(
        SeatRow.entries.firstOrNull { it.name == store.getString("row:$uri", null) } ?: SeatRow.MIDDLE,
        SeatColumn.entries.firstOrNull { it.name == store.getString("column:$uri", null) } ?: SeatColumn.CENTER,
    )

    internal fun savePlacement(uri: String, placement: CinemaPlacement) = store.edit { writePlacement(uri, placement) }

    internal fun saveLayout(uri: String, placement: CinemaPlacement, mode: CinemaAudioMode, follow: Boolean) = store.edit {
        writePlacement(uri, placement)
        putString("audio:$uri", mode.name)
        putBoolean("follow", follow)
    }

    private fun SharedPreferences.Editor.writePlacement(uri: String, placement: CinemaPlacement) {
        putFloat("scale:$uri", placement.shape.scale)
        putInt("horizontal:$uri", placement.shape.horizontal)
        putInt("vertical:$uri", placement.shape.vertical)
        putString("row:$uri", placement.seat.row.name)
        putString("column:$uri", placement.seat.column.name)
        putString("profile:$uri", placement.profile?.name)
    }

    private fun audioMode(uri: String?, fallback: CinemaAudioMode): CinemaAudioMode =
        CinemaAudioMode.entries.firstOrNull { it.name == store.getString("audio:$uri", null) } ?: fallback

    internal fun saveAudioMode(uri: String?, mode: CinemaAudioMode) {
        if (uri != null) store.edit { putString("audio:$uri", mode.name) }
    }

    internal fun saveDepthSynthesis(uri: String?, synthesis: DepthSynthesis) {
        if (uri != null) store.edit { putString("depth_synthesis:$uri", synthesis.name) }
    }

    private fun generatedDepth(uri: String?): Boolean = uri != null && store.getBoolean("depth:$uri", false)

    internal fun saveGeneratedDepth(uri: String?, enabled: Boolean) {
        if (uri != null) store.edit { putBoolean("depth:$uri", enabled) }
    }

    internal fun interaction() = CinemaInteraction(
        pinchOnly = store.getBoolean("overlay_pinch_only", false),
        follow = store.getBoolean("follow", false),
        palmEnabled = store.getBoolean("palm_enabled", false),
        holdMillis = store.getInt("hold_ms", 1000).coerceIn(500, 3000),
        depthStrength = store.getFloat("depth_strength", .6f).coerceIn(.1f, 1f),
    )

    internal fun saveInteraction(settings: CinemaInteraction) = store.edit {
        putBoolean("overlay_pinch_only", settings.pinchOnly)
        putBoolean("follow", settings.follow)
        putBoolean("palm_enabled", settings.palmEnabled)
        putInt("hold_ms", settings.holdMillis)
        putFloat("depth_strength", settings.depthStrength)
    }
}

internal data class CinemaShape(val scale: Float, val horizontal: Int, val vertical: Int)
