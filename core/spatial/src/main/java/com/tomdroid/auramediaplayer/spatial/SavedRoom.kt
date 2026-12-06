package com.tomdroid.auramediaplayer.spatial

import android.content.Context
import android.annotation.SuppressLint
import androidx.xr.arcore.Anchor
import androidx.xr.arcore.AnchorCreateSuccess
import androidx.xr.runtime.AnchorPersistenceMode
import androidx.xr.runtime.Config
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.*
import androidx.xr.scenecore.AnchorSpace
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.scene
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.WeakHashMap

/** Named movie and music snapshots share one spatial origin. Only anchor IDs survive a tracking session. */
class SavedRooms(context: Context) {
    private val prefs = context.getSharedPreferences("room_setups", Context.MODE_PRIVATE)
    val names get() = prefs.all.keys.filter { it.startsWith("room:") }.map { it.removePrefix("room:") }.sorted()
    val active get() = prefs.getString("selected", null)
    fun select(name: String) { prefs.edit().putString("selected", name).apply() }
    fun room(name: String): JSONObject? = prefs.getString("room:$name", null)?.let(::JSONObject)
    fun latestGarden(json: String) { prefs.edit().putString("garden", json).apply() }

    @SuppressLint("MissingPermission")
    fun enableRecognition(session: Session) {
        if (session.config.anchorPersistence != AnchorPersistenceMode.LOCAL)
            session.configure(Config.Builder(session.config).setAnchorPersistence(AnchorPersistenceMode.LOCAL).build())
    }

    @SuppressLint("MissingPermission")
    suspend fun save(name: String, session: Session, origin: Pose, screen: JSONObject): Boolean {
        val scene = session.scene
        val anchor = try {
            enableRecognition(session)
            val pose = scene.activitySpace.transformPoseTo(origin, scene.perceptionSpace)
            (Anchor.create(session, pose) as? AnchorCreateSuccess)?.anchor
        } catch (_: RuntimeException) { null }
        val uuid = try { withTimeoutOrNull(2500) { anchor?.persist() } }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
        finally { anchor?.detach() }
        val prior = room(name)
        val relative = gardenOrigins[session]?.let { origin.inverse compose it }
        val data = JSONObject().put("screen", screen).put("anchor", uuid?.toString())
            .put("garden", prefs.getString("garden", null)).put("gardenOffset",
                relative?.let(::encode) ?: prior?.optJSONArray("gardenOffset") ?: encode(Pose.Identity))
        val old = prior?.optString("anchor")
        prefs.edit().putString("room:$name", data.toString()).putString("selected", name).apply()
        origins[session] = name to origin
        if (!old.isNullOrEmpty()) runCatching { Anchor.unpersist(session, UUID.fromString(old)) }
        return uuid != null
    }

    @SuppressLint("MissingPermission")
    suspend fun locate(session: Session, name: String, fallback: Pose, center: Boolean = false): Pose {
        if (!center) origins[session]?.takeIf { it.first == name }?.let { return it.second }
        val id = room(name)?.optString("anchor").orEmpty()
        val located = if (!center && id.isNotBlank()) try {
            val anchor = (Anchor.load(session, UUID.fromString(id)) as? AnchorCreateSuccess)?.anchor
            anchor?.let {
                try {
                    val space = AnchorSpace.create(session, it)
                    withTimeoutOrNull(1500) {
                        while (space.state == AnchorSpace.State.UNANCHORED) delay(32)
                        if (space.state == AnchorSpace.State.ANCHORED) space.getPose(Space.ACTIVITY) else null
                    }
                } finally { it.detach() }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null } else null
        return (located ?: fallback).also { origins[session] = name to it }
    }

    companion object {
        private val origins = WeakHashMap<Session, Pair<String, Pose>>()
        val gardenOrigins = WeakHashMap<Session, Pose>()
        fun encode(p: Pose) = JSONArray(listOf(p.translation.x,p.translation.y,p.translation.z,
            p.rotation.x,p.rotation.y,p.rotation.z,p.rotation.w).map(Float::toDouble))
        fun decode(a: JSONArray) = Pose(Vector3(a.getDouble(0).toFloat(),a.getDouble(1).toFloat(),a.getDouble(2).toFloat()),
            Quaternion(a.getDouble(3).toFloat(),a.getDouble(4).toFloat(),a.getDouble(5).toFloat(),a.getDouble(6).toFloat()))
    }
}
