package com.tomdroid.auramediaplayer.cinema

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.runtime.Session
import androidx.xr.scenecore.scene
import com.tomdroid.auramediaplayer.cinema.CinemaMessage.Event
import com.tomdroid.auramediaplayer.cinema.CinemaMessage.Intent
import com.tomdroid.auramediaplayer.cinema.depth.DepthVideoOutput
import com.tomdroid.auramediaplayer.cinema.depth.DepthVideoStatus
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import com.tomdroid.auramediaplayer.playerui.R as PlayerR
import com.tomdroid.auramediaplayer.playerui.WindowPlayer

@Composable
fun ImmersivePlayer(
    session: Session,
    playback: LocalPlayback,
    onOpen: () -> Unit,
    onMusic: () -> Unit,
    onMacMedia: (() -> Unit)? = null,
    onPhotos: (() -> Unit)? = null,
) {
    val cinema: CinemaViewModel = viewModel()
    val state by cinema.state.collectAsStateWithLifecycle()
    val capabilities = LocalSpatialCapabilities.current
    val documentUri = playback.documentUri
    val opening = playback.openSequence
    val movie = remember(documentUri, opening) { documentUri?.let { CinemaMovie(it, opening) } }
    val movieReady = state.movie == movie
    val configuration = state.configuration.takeIf { movieReady } ?: CinemaConfiguration()
    LaunchedEffect(movie) { cinema.accept(Event.Opened(movie)) }

    val mount = rememberCinemaScreen(
        session, movie, movieReady, playback.title != null, capabilities.isContent3dEnabled,
        playback.eyeAspect, state.interaction, configuration,
    )
    val screen = mount.screen
    var controlPanelReady by remember(screen) { mutableStateOf<Boolean?>(null) }
    var notice by remember { mutableStateOf<Int?>(null) }
    val permissions = rememberCinemaPermissions(screen, cinema::accept) { notice = it }
    val tracking = remember(session, permissions.handsAllowed) { CinemaHandTracking() }
    val palmEnabled = state.interaction.palmEnabled && permissions.handsAllowed
    var holdMillis by remember(state.interaction.holdMillis) { mutableIntStateOf(state.interaction.holdMillis) }
    val isClear = movieReady && state.clearView is CinemaClearView.Hidden
    val showVideo = !isClear && playback.error == null && controlPanelReady != false
    val toggleClearView: () -> Unit = {
        cinema.accept(Intent.ToggleClearView(movie, playback.wantsToPlay && !playback.ended && playback.error == null))
        tracking.controls?.waitForLookAway()
    }
    val currentMovie by rememberUpdatedState(movie)
    LaunchedEffect(cinema, playback) {
        cinema.playbackEffects.collect { effect ->
            if (effect.movie == currentMovie) {
                if (effect.play) playback.play() else playback.pause()
            }
        }
    }
    DisposableEffect(cinema) {
        onDispose { cinema.accept(Event.SceneDetached) }
    }

    val status = playback.error ?: notice?.let { stringResource(it) }
        ?: if (playback.audioUnavailable) stringResource(PlayerR.string.error_audio_codec) else null
    val expanded = state.panel != CinemaPanel.Toolbar
    CinemaScreenEffects(
        session, screen, playback, movie, state, configuration, tracking, permissions.handsAllowed, showVideo, isClear,
        keepControls = expanded || (!state.interaction.pinchOnly && status != null),
        hideMainPanel = controlPanelReady == true,
        send = cinema::accept,
    )
    CinemaTrackingEffect(session, tracking, screen, showVideo, permissions.handsAllowed, palmEnabled, holdMillis,
        onClearView = toggleClearView, onNotice = { notice = it })
    CinemaBackHandler(screen, isClear, state.awaitingCenter, toggleClearView, cinema::accept)

    val audioMode = configuration.audio
    CinemaAudio(session, screen.takeUnless { isClear }, playback, audioMode, capabilities.isSpatialAudioEnabled) {
        if (movie != null) cinema.accept(Event.AudioChanged(movie, audioMode, it))
    }
    var depthStrength by remember(movie, configuration.depthStrength) { mutableFloatStateOf(configuration.depthStrength) }
    var depthStatus by remember { mutableStateOf(DepthVideoStatus.OFF) }
    val compareIn2d = movieReady && state.compareIn2d
    val sourceStereo = playback.stereo.sideBySide
    val canToggleDepth = movieReady && !sourceStereo
    val showing3d = sourceStereo || (configuration.generatedDepth && !compareIn2d &&
        depthStatus != DepthVideoStatus.UNAVAILABLE)
    DepthVideoOutput(screen.takeUnless { controlPanelReady == false }, playback, configuration.generatedDepth,
        depthStrength, compareIn2d, configuration.depthSynthesis, configuration.depthModel, state.depthRetry) { depthStatus = it }

    if (screen == null || controlPanelReady == false) {
        if (mount.creationFinished) WindowPlayer(playback, onOpen, onFullSpace = null, onMusic = onMusic,
            onMacMedia = onMacMedia, onPhotos = onPhotos)
    } else if (!isClear) {
        val roomSetups: RoomSetupViewModel = viewModel()
        val barHeight = when {
            expanded -> 480.dp
            playback.nextEpisode != null && !playback.nextDismissed && playback.duration - playback.position in 0..20000 -> CINEMA_BAR_HEIGHT + 104.dp
            permissions.handsAllowed && status == null -> CINEMA_BAR_HEIGHT
            else -> CINEMA_BAR_HEIGHT + 56.dp
        }
        VideoControlPanel(screen, 620.dp, barHeight, expanded, { controlPanelReady = it }) {
            CinemaControlContent(
                screen, playback, movie, state, configuration, roomSetups,
                CinemaPanelControls(palmEnabled, holdMillis, depthStrength, depthStatus, showing3d, canToggleDepth, status),
                CinemaPanelNavigation(onOpen, onMusic, onMacMedia, onPhotos) { session.scene.requestHomeSpace() },
                permissions, cinema::accept, toggleClearView,
                startCenter = {
                    val hands = tracking.controls
                    hands?.resetGrab()
                    if (hands != null) cinema.accept(Intent.BeginCenter) else screen.recenter(useCurrentView = true)
                },
                clearNotice = { notice = null },
                changeHoldMillis = { holdMillis = it },
                changeDepthStrength = { depthStrength = it },
                commitDepthStrength = { if (movie != null) cinema.accept(Intent.SetDepthStrength(movie, depthStrength)) },
            )
        }
    }
}
