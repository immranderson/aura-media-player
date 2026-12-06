package com.tomdroid.auramediaplayer.cinema

import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch

private const val HAND_PERMISSION = "android.permission.HAND_TRACKING"
private const val ROOM_PERMISSION = "android.permission.SCENE_UNDERSTANDING_COARSE"

internal data class CinemaPermissionActions(
    val handsAllowed: Boolean,
    val requestHands: () -> Unit,
    val setPalmShortcut: (Boolean) -> Unit,
    val toggleRoomPin: () -> Unit,
)

@Composable
internal fun rememberCinemaPermissions(
    screen: SpatialScreen?,
    send: (CinemaMessage) -> Unit,
    onNotice: (Int?) -> Unit,
): CinemaPermissionActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var allowed by remember(context) { mutableStateOf(context.hasPermission(HAND_PERMISSION)) }
    var pendingPalm by rememberSaveable { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) allowed = context.hasPermission(HAND_PERMISSION)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val requestHands = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted
        onNotice(if (granted) null else R.string.hand_permission_denied)
        if (granted && pendingPalm) send(CinemaSetting.PalmShortcut(true))
        pendingPalm = false
    }

    fun pin(target: SpatialScreen?) {
        if (target == null) return
        scope.launch {
            target.setFollow(false)
            send(CinemaSetting.Follow(false))
            onNotice(if (target.pin()) null else R.string.pin_failed)
        }
    }
    val requestPin = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) pin(screen) else onNotice(R.string.pin_permission_denied)
    }
    return CinemaPermissionActions(
        handsAllowed = allowed,
        requestHands = { requestHands.launch(HAND_PERMISSION) },
        setPalmShortcut = { enabled ->
            onNotice(null)
            if (!enabled || allowed) {
                send(CinemaSetting.PalmShortcut(enabled))
            } else {
                pendingPalm = true
                requestHands.launch(HAND_PERMISSION)
            }
        },
        toggleRoomPin = {
            onNotice(null)
            when {
                screen?.pinned == true -> screen.unpin()
                context.hasPermission(ROOM_PERMISSION) -> pin(screen)
                else -> requestPin.launch(ROOM_PERMISSION)
            }
        },
    )
}

private fun Context.hasPermission(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
