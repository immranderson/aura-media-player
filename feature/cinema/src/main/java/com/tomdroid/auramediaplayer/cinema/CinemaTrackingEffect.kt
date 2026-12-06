package com.tomdroid.auramediaplayer.cinema

import android.annotation.SuppressLint
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Config
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionConfigureSuccess
import androidx.xr.scenecore.scene

internal class CinemaHandTracking {
    var controls by mutableStateOf<HandControls?>(null)
    var attempted by mutableStateOf(false)
}

/** Runs the head and hand streams for the current cinema session. */
@Composable
internal fun CinemaTrackingEffect(
    session: Session,
    trackingState: CinemaHandTracking,
    screen: SpatialScreen?,
    showVideo: Boolean,
    handPermission: Boolean,
    palmEnabled: Boolean,
    holdMillis: Int,
    onClearView: () -> Unit,
    onNotice: (Int) -> Unit,
) {
    val needsHead = screen != null
    val needsHands = handPermission && needsHead
    val onClear by rememberUpdatedState(onClearView)
    val reportNotice by rememberUpdatedState(onNotice)
    val viewport by rememberUpdatedState(screen)
    val gestureTarget by rememberUpdatedState(screen?.takeIf { showVideo && !it.pinning })
    val hold by rememberUpdatedState(holdMillis)
    val palmLook by rememberUpdatedState(palmEnabled && needsHead)
    LaunchedEffect(session, needsHands, needsHead) {
        if (!needsHead) return@LaunchedEffect
        val oldConfig = session.config
        val tracking = startTracking(session, needsHands, needsHead = true) ?: run {
            if (needsHands) reportNotice(R.string.hand_unavailable)
            startTracking(session, needsHands = false, needsHead = true)
        }
        trackingState.attempted = true
        if (tracking == null) {
            reportNotice(R.string.head_tracking_unavailable)
            return@LaunchedEffect
        }
        try {
            trackingState.controls = tracking.hands
            Log.d("AuraHands", "System pinch input enabled, hand joints enabled=${tracking.hands.jointsEnabled}")
            val perception = session.scene.perceptionSpace
            val activity = session.scene.activitySpace
            session.state.collect {
                val frameMillis = SystemClock.uptimeMillis()
                val head = tracking.device?.state?.value
                    ?.takeIf { it.trackingState == TrackingState.TRACKING }?.devicePose
                val headInActivity = head?.let { perception.transformPoseTo(it, activity) }
                // Update the movie pose before projecting any input from this tracking sample.
                val target = viewport
                val launchTarget = if (target?.readyForGestures == false && head != null) {
                    perception.transformPoseTo(centeredCinemaPose(head), activity)
                } else null
                target?.updateView(headInActivity, launchTarget, frameMillis)
                tracking.hands.update(
                    frameMillis, gestureTarget?.takeIf { it.readyForGestures },
                    { perception.transformPoseTo(it, activity) }, palmLook, head, headInActivity, hold.toLong(), onClear,
                )
            }
        } finally {
            tracking.hands.resetGrab()
            trackingState.controls = null
            trackingState.attempted = false
            runCatching { session.configure(oldConfig) }
        }
    }
}
@SuppressLint("MissingPermission")
private fun startTracking(session: Session, needsHands: Boolean, needsHead: Boolean): Tracking? {
    val oldConfig = session.config
    val config = Config.Builder(oldConfig)
        .setHandTracking(if (needsHands) HandTrackingMode.BOTH else oldConfig.handTracking)
        .setDeviceTracking(if (needsHead) DeviceTrackingMode.SPATIAL else oldConfig.deviceTracking)
        .build()
    return runCatching {
        if (session.configure(config) is SessionConfigureSuccess) {
            try {
                Tracking(
                    hands = HandControls(session, jointsEnabled = needsHands),
                    device = if (needsHead) ArDevice.getInstance(session) else null,
                )
            } catch (error: RuntimeException) {
                session.configure(oldConfig)
                throw error
            }
        } else null
    }.onFailure { Log.w("AuraHands", "Could not configure tracking", it) }.getOrNull()
}

private data class Tracking(val hands: HandControls, val device: ArDevice?)
