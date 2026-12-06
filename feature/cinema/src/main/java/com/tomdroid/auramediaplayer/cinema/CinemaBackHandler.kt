package com.tomdroid.auramediaplayer.cinema

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import com.tomdroid.auramediaplayer.cinema.CinemaMessage.Intent

internal enum class CinemaBackAction { CANCEL_CENTER, HIDE_CONTROLS, RECALL_OPTIONS }

internal fun cinemaBackAction(awaitingCenter: Boolean, recalled: Boolean, interactive: Boolean): CinemaBackAction = when {
    awaitingCenter -> CinemaBackAction.CANCEL_CENTER
    recalled && interactive -> CinemaBackAction.HIDE_CONTROLS
    else -> CinemaBackAction.RECALL_OPTIONS
}

@Composable
internal fun CinemaBackHandler(
    screen: SpatialScreen?,
    isClear: Boolean,
    awaitingCenter: Boolean,
    toggleClearView: () -> Unit,
    send: (CinemaMessage) -> Unit,
) {
    BackHandler(enabled = isClear || screen != null) {
        if (isClear) toggleClearView()
        val target = screen ?: return@BackHandler
        when (cinemaBackAction(awaitingCenter, target.controlsRecalled, target.controlsInteractive)) {
            CinemaBackAction.CANCEL_CENTER -> {
                send(Intent.CancelCenter)
                target.cancelCenter()
                target.recallControls()
            }
            CinemaBackAction.HIDE_CONTROLS -> target.hideControls()
            CinemaBackAction.RECALL_OPTIONS -> {
                send(Intent.ShowPanel(CinemaPanel.Options))
                target.recallControls()
            }
        }
    }
}
