package com.tomdroid.auramediaplayer.cinema

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CinemaPreferences @Inject constructor(@ApplicationContext context: Context) {
    private val store = context.getSharedPreferences("cinema", Context.MODE_PRIVATE)

    internal fun shape(uri: String): CinemaShape = CinemaShape(
        store.getFloat("scale:$uri", 1f).takeIf { it.isFinite() && it > 0f } ?: 1f,
        store.getInt("horizontal:$uri", 0),
        store.getInt("vertical:$uri", 0),
    )

    internal fun saveShape(uri: String, shape: CinemaShape) = store.edit {
        putFloat("scale:$uri", shape.scale)
        putInt("horizontal:$uri", shape.horizontal)
        putInt("vertical:$uri", shape.vertical)
    }

    var overlayOnPinch: Boolean
        get() = store.getBoolean("overlay_pinch_only", false)
        set(value) = store.edit { putBoolean("overlay_pinch_only", value) }

    var palmEnabled: Boolean
        get() = store.getBoolean("palm_enabled", false)
        set(value) = store.edit { putBoolean("palm_enabled", value) }

    var follow: Boolean
        get() = store.getBoolean("follow", false)
        set(value) = store.edit { putBoolean("follow", value) }

    var holdMillis: Int
        get() = store.getInt("hold_ms", 1000).coerceIn(500, 3000)
        set(value) = store.edit { putInt("hold_ms", value.coerceIn(500, 3000)) }
}

internal data class CinemaShape(val scale: Float, val horizontal: Int, val vertical: Int)
