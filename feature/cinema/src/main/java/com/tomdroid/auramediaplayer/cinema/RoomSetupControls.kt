package com.tomdroid.auramediaplayer.cinema

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch


@Composable
internal fun RoomSetupControls(screen: SpatialScreen, model: RoomSetupViewModel, apply: (CinemaPlacement) -> Unit) {
    val context = LocalContext.current
    val state by model.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(state.active.orEmpty()) }
    val permission = "android.permission.SCENE_UNDERSTANDING_COARSE"
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val grant = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {
        pending?.invoke()
        pending = null
    }
    fun withRoomAccess(action: () -> Unit) {
        if (context.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) action()
        else { pending = action; grant.launch(permission) }
    }
    Text("Room setups", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(name, { name = it.take(60) }, singleLine = true, label = { Text("Setup name") })
    Row {
        TextButton(enabled = name.isNotBlank() && !state.busy, onClick = { withRoomAccess {
            val key = name.trim()
            scope.launch { model.save(key, screen.roomSession, screen.pose(), screen.placement()) }
        } }) { Text(if (name.trim() in state.names) "Update room setup" else "Save room setup") }
    }
    for (key in state.names) {
        fun restore(center: Boolean) {
            scope.launch {
                val room = model.load(key, screen.roomSession, screen.roomCenter(), center) ?: return@launch
                screen.unpin()
                screen.setFollow(false)
                apply(room.placement)
                screen.placeRoom(room.pose)
                name = key
            }
        }
        Row {
            TextButton(enabled = !state.busy, onClick = { withRoomAccess { restore(false) } }) { Text("Load $key") }
            TextButton(enabled = !state.busy, onClick = { restore(true) }) { Text("Center here") }
        }
    }
    state.notice?.let { Text(it) }
}
