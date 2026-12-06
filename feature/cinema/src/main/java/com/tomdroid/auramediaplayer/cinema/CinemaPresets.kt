package com.tomdroid.auramediaplayer.cinema

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal enum class SeatRow(val title: String, val meters: Float) {
    FRONT("Front", 1.1f), MIDDLE("Middle", 1.5f), BACK("Back", 2.1f),
}

internal enum class SeatColumn(val title: String, val meters: Float) {
    LEFT("Left", -.5f), CENTER("Center", 0f), RIGHT("Right", .5f),
}

internal data class CinemaSeat(val row: SeatRow = SeatRow.MIDDLE, val column: SeatColumn = SeatColumn.CENTER) {
    val distance get() = row.meters
    val lateral get() = column.meters
}

internal enum class TheaterProfile(val title: String, val viewingAngle: Double, val curve: Int, val seat: CinemaSeat) {
    THEATER("Theater", 36.0, 0, CinemaSeat()),
    XD("XD-style", 49.0, 35, CinemaSeat()),
    IMAX("IMAX-style", 65.0, 65, CinemaSeat(SeatRow.BACK));

    fun shape(unscaledWidth: Float): CinemaShape {
        val unitEdge = CinemaSurface(1f, 1f, curve).pointAt(.5f, 0f)
        val tangent = kotlin.math.tan(Math.toRadians(viewingAngle * .5))
        val width = seat.distance * tangent / (unitEdge.x + unitEdge.z * tangent)
        return CinemaShape((width / unscaledWidth).toFloat().coerceAtLeast(MIN_SCREEN_SCALE), curve, 0)
    }
}

internal data class CinemaPreset(
    val name: String,
    val shape: CinemaShape,
    val seat: CinemaSeat = CinemaSeat(),
    val audio: CinemaAudioMode = CinemaAudioMode.DEVICE,
    val id: String = UUID.randomUUID().toString(),
    val depth: CinemaPresetDepth? = null,
)

@Singleton
internal class CinemaPresetRepository @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("cinema_presets", Context.MODE_PRIVATE)

    fun load(): CinemaPresetState {
        val presets = readPresets()
        val default = preferences.getString("default_preset", null)?.takeIf { id -> presets.any { it.id == id } }
        val encoded = preferences.getString("quick_presets", null)
        val quick = if (encoded == null) presets.take(MAX_QUICK_PRESETS).map(CinemaPreset::id)
        else runCatching {
            val slots = JSONArray(encoded)
            List(slots.length()) { slots.getString(it) }
                .filter { id -> presets.any { it.id == id } }.distinct().take(MAX_QUICK_PRESETS)
        }.getOrDefault(emptyList())
        return CinemaPresetState(presets, default, quick)
    }

    private fun readPresets(): List<CinemaPreset> = runCatching {
        val entries = JSONArray(preferences.getString("presets", "[]"))
        buildList {
            for (index in 0 until entries.length()) {
                val item = entries.getJSONObject(index)
                val scale = item.getDouble("scale").toFloat()
                val horizontal = item.getInt("horizontal")
                val vertical = item.getInt("vertical")
                val name = item.getString("name")
                if (name.isNotBlank() && scale.isFinite() && scale >= MIN_SCREEN_SCALE &&
                    horizontal in -MAX_CURVE_DEGREES..MAX_CURVE_DEGREES &&
                    vertical in -MAX_VERTICAL_CURVE..MAX_VERTICAL_CURVE) {
                    val seat = CinemaSeat(
                        SeatRow.entries.firstOrNull { it.name == item.optString("row") } ?: SeatRow.MIDDLE,
                        SeatColumn.entries.firstOrNull { it.name == item.optString("column") } ?: SeatColumn.CENTER,
                    )
                    val audio = CinemaAudioMode.entries.firstOrNull { it.name == item.optString("audio") } ?: CinemaAudioMode.DEVICE
                    val id = item.optString("id").ifBlank { UUID.nameUUIDFromBytes(name.toByteArray(Charsets.UTF_8)).toString() }
                    val depth = item.optJSONObject("depth")?.let {
                        CinemaPresetDepth(
                            it.optBoolean("enabled"),
                            it.optDouble("strength", DEFAULT_DEPTH_STRENGTH.toDouble()).toFloat()
                                .takeIf(Float::isFinite)?.coerceIn(.1f, 1f) ?: DEFAULT_DEPTH_STRENGTH,
                            DepthSynthesis.entries.firstOrNull { mode -> mode.name == it.optString("synthesis") }
                                ?: DepthSynthesis.EDGE_AWARE,
                            DepthModel.entries.firstOrNull { model -> model.name == it.optString("model") }
                                ?: DepthModel.ZIP_DEPTH,
                        )
                    }
                    add(CinemaPreset(name, CinemaShape(scale, horizontal, vertical), seat, audio, id, depth))
                }
            }
        }
    }.getOrDefault(emptyList())

    fun save(state: CinemaPresetState) {
        val entries = JSONArray()
        state.presets.forEach { preset ->
            val item = JSONObject().put("id", preset.id).put("name", preset.name).put("scale", preset.shape.scale.toDouble())
                .put("horizontal", preset.shape.horizontal).put("vertical", preset.shape.vertical).put("row", preset.seat.row.name)
                .put("column", preset.seat.column.name).put("audio", preset.audio.name)
            preset.depth?.let {
                item.put("depth", JSONObject().put("enabled", it.enabled).put("strength", it.strength.toDouble())
                    .put("synthesis", it.synthesis.name).put("model", it.model.name))
            }
            entries.put(item)
        }
        preferences.edit {
            putString("presets", entries.toString())
            putString("default_preset", state.defaultId)
            putString("quick_presets", JSONArray(state.quickIds).toString())
        }
    }
}

internal const val MAX_QUICK_PRESETS = 3

internal data class CinemaPresetState(
    val presets: List<CinemaPreset>,
    val defaultId: String? = null,
    val quickIds: List<String> = emptyList(),
) {
    val defaultPreset get() = presets.firstOrNull { it.id == defaultId }
    val quickPresets get() = quickIds.mapNotNull { id -> presets.firstOrNull { it.id == id } }
}

internal sealed interface CinemaPresetIntent {
    data class Save(val preset: CinemaPreset) : CinemaPresetIntent
    data class Update(val preset: CinemaPreset) : CinemaPresetIntent
    data class Delete(val id: String) : CinemaPresetIntent
    data class SetDefault(val id: String?) : CinemaPresetIntent
    data class ToggleQuick(val id: String) : CinemaPresetIntent
}

internal fun reducePresets(current: CinemaPresetState, intent: CinemaPresetIntent): CinemaPresetState {
    fun clean(preset: CinemaPreset): CinemaPreset? {
        val name = preset.name.trim()
        return preset.copy(name = name).takeIf {
            name.isNotBlank() && current.presets.none { other ->
                other.id != preset.id && other.name.equals(name, ignoreCase = true)
            }
        }
    }

    return when (intent) {
        is CinemaPresetIntent.Save -> {
            val preset = clean(intent.preset) ?: return current
            if (current.presets.any { it.id == preset.id }) current
            else current.copy(
                presets = current.presets + preset,
                quickIds = if (current.quickIds.size < MAX_QUICK_PRESETS) current.quickIds + preset.id else current.quickIds,
            )
        }
        is CinemaPresetIntent.Update -> {
            val preset = clean(intent.preset) ?: return current
            current.copy(presets = current.presets.map { if (it.id == preset.id) preset else it })
        }
        is CinemaPresetIntent.Delete -> current.copy(
            presets = current.presets.filterNot { it.id == intent.id },
            defaultId = current.defaultId.takeUnless { it == intent.id },
            quickIds = current.quickIds - intent.id,
        )
        is CinemaPresetIntent.ToggleQuick -> when {
            intent.id in current.quickIds -> current.copy(quickIds = current.quickIds - intent.id)
            current.quickIds.size < MAX_QUICK_PRESETS && current.presets.any { it.id == intent.id } ->
                current.copy(quickIds = current.quickIds + intent.id)
            else -> current
        }
        is CinemaPresetIntent.SetDefault -> {
            if (intent.id == null || current.presets.any { it.id == intent.id }) current.copy(defaultId = intent.id)
            else current
        }
    }
}
