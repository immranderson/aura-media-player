package com.tomdroid.auramediaplayer.music

import android.content.Context
import androidx.core.content.edit
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerRoute
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONArray
import org.json.JSONObject

internal data class ListeningLayout(val name: String, val gardens: List<Garden>, val poses: Map<Int, Pose>)

@Singleton
internal class ListeningLayoutRepository @Inject constructor(@ApplicationContext context: Context) {
    private val store = context.getSharedPreferences("listening_layouts", Context.MODE_PRIVATE)

    fun selectedScene(): ListeningScene =
        ListeningScene.entries.firstOrNull { it.name == store.getString("scene", null) && it != ListeningScene.KALEIDOSCOPE }
            ?: ListeningScene.RESONANCE

    fun saveScene(scene: ListeningScene) = store.edit { putString("scene", scene.name) }

    private val rooms = com.tomdroid.auramediaplayer.spatial.SavedRooms(context)
    fun activeRoom(): ListeningLayout? = rooms.active?.let { rooms.room(it)?.optString("garden") }
        ?.takeIf { it.isNotBlank() }?.let { decode(it).firstOrNull() }
    fun rememberArrangement(state: ListeningState) {
        rooms.latestGarden(encode(listOf(ListeningLayout("Current", state.gardens, state.placements))).toString())
    }
    fun load() = decode(store.getString("layouts", "[]").orEmpty())
    private fun decode(json: String): List<ListeningLayout> = runCatching {
        val data = JSONArray(json)
        (0 until data.length()).mapNotNull { i ->
            runCatching {
                val layout = data.getJSONObject(i)
                val objects = layout.getJSONArray("objects")
                val gardens = mutableListOf<Garden>()
                val poses = mutableMapOf<Int, Pose>()
                for (j in 0 until objects.length()) {
                    val item = objects.getJSONObject(j)
                    val id = item.getInt("id")
                    val style = GardenStyle.entries.firstOrNull { it.name == item.optString("style") } ?: continue
                    val route = SpeakerRoute.entries.firstOrNull { it.name == item.optString("route") } ?: SpeakerRoute.OFF
                    val dispersion = SpeakerDispersion.entries.firstOrNull { it.name == item.optString("dispersion") }
                        ?: SpeakerDispersion.WIDE
                    gardens.add(Garden(id, style, route, dispersion))
                    val transform = item.optJSONArray("pose") ?: continue
                    val values = (0..6).map { transform.getDouble(it).toFloat() }
                    if (values.all { it.isFinite() }) {
                        poses[id] = Pose(Vector3(values[0], values[1], values[2]),
                            Quaternion(values[3], values[4], values[5], values[6]))
                    }
                }
                ListeningLayout(layout.getString("name"), gardens, poses)
            }.getOrNull()
        }
    }.getOrDefault(emptyList())

    private fun encode(layouts: List<ListeningLayout>): JSONArray {
        val data = JSONArray()
        layouts.forEach { layout ->
            val objects = JSONArray()
            layout.gardens.forEach { garden ->
                val item = JSONObject().put("id", garden.id).put("style", garden.style.name).put("route", garden.route.name)
                if (garden.style == GardenStyle.SPEAKER) item.put("dispersion", garden.dispersion.name)
                layout.poses[garden.id]?.let { pose ->
                    val t = pose.translation
                    val r = pose.rotation
                    item.put("pose", JSONArray(listOf(t.x, t.y, t.z, r.x, r.y, r.z, r.w).map(Float::toDouble)))
                }
                objects.put(item)
            }
            data.put(JSONObject().put("name", layout.name).put("objects", objects))
        }
        return data
    }

    fun save(layouts: List<ListeningLayout>) {
        store.edit { putString("layouts", encode(layouts).toString()) }
    }
}
