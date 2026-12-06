package com.tomdroid.auramediaplayer.cinema

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import com.tomdroid.auramediaplayer.spatial.SavedRooms
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

internal data class RestoredCinemaRoom(val placement: CinemaPlacement, val pose: Pose)
internal data class RoomSetupState(val names: List<String>, val active: String?, val busy: Boolean = false, val notice: String? = null)

internal class CinemaRoomRepository @Inject constructor(@ApplicationContext context: Context) {
    private val rooms = SavedRooms(context)
    fun state() = RoomSetupState(rooms.names, rooms.active)

    suspend fun save(name: String, session: Session, pose: Pose, placement: CinemaPlacement): Boolean {
        val data = JSONObject().put("scale", placement.shape.scale.toDouble()).put("h", placement.shape.horizontal)
            .put("v", placement.shape.vertical).put("row", placement.seat.row.name).put("column", placement.seat.column.name)
        return rooms.save(name, session, pose, data)
    }

    suspend fun load(name: String, session: Session, center: Pose, useCenter: Boolean): RestoredCinemaRoom? {
        val data = rooms.room(name)?.getJSONObject("screen") ?: return null
        if (!useCenter) runCatching { rooms.enableRecognition(session) }
        val pose = rooms.locate(session, name, center, useCenter)
        val shape = CinemaShape(data.getDouble("scale").toFloat(), data.getInt("h"), data.getInt("v"))
        val seat = CinemaSeat(SeatRow.valueOf(data.getString("row")), SeatColumn.valueOf(data.getString("column")))
        rooms.select(name)
        return RestoredCinemaRoom(CinemaPlacement(shape, seat), pose)
    }
}

@HiltViewModel
internal class RoomSetupViewModel @Inject constructor(private val rooms: CinemaRoomRepository) : ViewModel() {
    private val mutableState = MutableStateFlow(rooms.state())
    val state = mutableState.asStateFlow()

    // The panel owns the coroutine lifetime so closing its XR session cancels any pending anchor operation.
    suspend fun save(name: String, session: Session, pose: Pose, placement: CinemaPlacement) {
        perform {
            if (rooms.save(name, session, pose, placement)) "Saved in this room"
            else "Saved with centered placement for other sessions"
        }
    }

    suspend fun load(name: String, session: Session, center: Pose, useCenter: Boolean): RestoredCinemaRoom? {
        var restored: RestoredCinemaRoom? = null
        perform {
            restored = rooms.load(name, session, center, useCenter)
            if (restored == null) "This room setup is unavailable" else "Loaded $name"
        }
        return restored
    }

    private suspend fun perform(action: suspend () -> String) {
        if (mutableState.value.busy) return
        mutableState.value = mutableState.value.copy(busy = true, notice = null)
        var notice: String? = null
        try { notice = action() }
        catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) { notice = "Couldn’t open the room setup: ${error.localizedMessage}" }
        finally { mutableState.value = rooms.state().copy(notice = notice) }
    }
}
