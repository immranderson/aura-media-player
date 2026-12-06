package com.tomdroid.auramediaplayer.cinema

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpatialEnvironment
import androidx.xr.scenecore.scene
import com.tomdroid.auramediaplayer.cinema.CinemaMessage.Event
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import com.tomdroid.auramediaplayer.playerui.R as PlayerR
import kotlinx.coroutines.delay

internal data class CinemaScreenMount(val screen: SpatialScreen?, val creationFinished: Boolean)

@Composable
internal fun rememberCinemaScreen(
    session: Session,
    movie: CinemaMovie?,
    movieReady: Boolean,
    hasVideo: Boolean,
    hasSpatialVideo: Boolean,
    aspectRatio: Float,
    interaction: CinemaInteraction,
    configuration: CinemaConfiguration,
): CinemaScreenMount {
    val description = stringResource(R.string.video_screen)
    val pinchOnly = interaction.pinchOnly
    val metersPerDp = session.scene.virtualPixelDensity.convertPixelsToMeters(LocalDensity.current.density)
    val fitWidth = maxOf(1.15f, 880f * metersPerDp)
    var screen by remember(session) { mutableStateOf<SpatialScreen?>(null) }
    DisposableEffect(session) {
        val environment = session.scene.spatialEnvironment
        val previous = environment.preferredPassthroughOpacity
        environment.preferredPassthroughOpacity = 1f
        onDispose {
            if (environment.preferredPassthroughOpacity == 1f) {
                environment.preferredPassthroughOpacity =
                    if (previous in 0f..1f) previous else SpatialEnvironment.NO_PASSTHROUGH_OPACITY_PREFERENCE
            }
        }
    }

    var creationFinished by remember(session, hasVideo, hasSpatialVideo, fitWidth, movie) { mutableStateOf(false) }
    DisposableEffect(session, hasVideo, hasSpatialVideo, fitWidth, movie, movieReady) {
        val renderer = if (hasVideo && hasSpatialVideo && movieReady) {
            runCatching {
                SpatialScreen(
                    session = session,
                    startPose = session.scene.mainPanelEntity.getPose(Space.ACTIVITY),
                    fitWidth = fitWidth,
                    initialAspectRatio = aspectRatio,
                    description = description,
                    pinchOnly = pinchOnly,
                )
            }.onFailure { Log.w("AuraScreen", "Could not create spatial video", it) }.getOrNull()
                ?.apply {
                    setFollow(interaction.follow)
                    val placement = configuration.placement
                    val shape = placement?.shape ?: TheaterProfile.THEATER.shape(widthInMeters)
                    selectSeat(placement?.seat ?: TheaterProfile.THEATER.seat)
                    resize(shape.scale)
                    bend(shape.horizontal)
                    bendVertically(shape.vertical)
                }
        } else null
        creationFinished = movieReady
        screen = renderer
        onDispose { renderer?.dispose() }
    }
    return CinemaScreenMount(screen, creationFinished)
}

@Composable
internal fun CinemaScreenEffects(
    session: Session,
    currentScreen: SpatialScreen?,
    playback: LocalPlayback,
    movie: CinemaMovie?,
    state: CinemaState,
    configuration: CinemaConfiguration,
    tracking: CinemaHandTracking,
    handPermission: Boolean,
    showVideo: Boolean,
    isClear: Boolean,
    keepControls: Boolean,
    hideMainPanel: Boolean,
    send: (CinemaMessage) -> Unit,
) {
    SideEffect { currentScreen?.revealOnPinchOnly = state.interaction.pinchOnly }
    DisposableEffect(currentScreen, movie) {
        currentScreen?.onOverlayDismiss = { send(Event.OverlayDismissed) }
        currentScreen?.onCenterConfirmed = { send(Event.CenterConfirmed) }
        if (currentScreen != null && movie != null) {
            currentScreen.onPlacementCommitted = { send(Event.PlacementCommitted(movie, it)) }
            if (configuration.placement == null) {
                send(Event.PlacementCommitted(movie, currentScreen.placement(TheaterProfile.THEATER)))
            }
        }
        onDispose {
            currentScreen?.onPlacementCommitted = null
            currentScreen?.onOverlayDismiss = null
            currentScreen?.onCenterConfirmed = null
        }
    }
    LaunchedEffect(currentScreen, state.awaitingCenter) {
        if (state.awaitingCenter) currentScreen?.beginCenter()
        else currentScreen?.cancelCenter()
    }
    LaunchedEffect(currentScreen, playback.cues, playback.captionStyle) { currentScreen?.setCaptions(playback.captionStyle, playback.cues) }
    LaunchedEffect(currentScreen, playback.stereo, playback.eyeAspect) {
        currentScreen?.setStereo(playback.stereo)
        currentScreen?.setAspectRatio(playback.eyeAspect)
    }
    LaunchedEffect(currentScreen, movie) {
        tracking.controls?.resetGrab()
        currentScreen?.prepareForVideo()
        delay(900)
        currentScreen?.useLaunchPanelIfUntracked()
    }
    LaunchedEffect(currentScreen, showVideo) {
        currentScreen?.show(showVideo)
    }
    LaunchedEffect(currentScreen, tracking.attempted, handPermission, tracking.controls, showVideo) {
        currentScreen?.setHandAdjustment(!showVideo || tracking.controls != null || (handPermission && !tracking.attempted))
    }

    var centerReady by remember(currentScreen) { mutableStateOf(false) }
    DisposableEffect(currentScreen, playback) {
        centerReady = currentScreen?.attachCenterButton { if (playback.error == null) playback.togglePlayback() } == true
        onDispose { currentScreen?.detachCenterButton() }
    }
    val pause = playback.wantsToPlay && !playback.ended
    val centerDescription = stringResource(when {
        playback.ended -> PlayerR.string.replay
        pause -> PlayerR.string.pause
        else -> PlayerR.string.play
    })
    LaunchedEffect(currentScreen, centerReady, pause, centerDescription) {
        currentScreen?.updateCenterButton(pause, centerDescription)
    }

    LaunchedEffect(currentScreen, currentScreen?.following, isClear) {
        val target = currentScreen ?: return@LaunchedEffect
        while (target.following && !isClear) {
            withFrameNanos { target.renderFollow(it / 1_000_000L) }
        }
    }
    LaunchedEffect(currentScreen, currentScreen?.controlsAnimating, keepControls, isClear) {
        val target = currentScreen ?: return@LaunchedEffect
        while (!isClear) {
            if (target.controlsAnimating) {
                withFrameNanos { target.updateControlsVisibility(keepControls) }
            } else {
                target.updateControlsVisibility(keepControls)
                if (!target.controlsAnimating) delay(120)
            }
        }
    }

    if (hideMainPanel && currentScreen != null) {
        DisposableEffect(session, currentScreen) {
            val mainPanel = session.scene.mainPanelEntity
            val wasEnabled = mainPanel.isEnabled()
            mainPanel.setEnabled(false)
            onDispose { mainPanel.setEnabled(wasEnabled) }
        }
    }
}
