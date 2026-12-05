package com.tomdroid.auramediaplayer.cinema

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.TrackingState
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.runtime.Config
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionConfigureSuccess
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpatialEnvironment
import androidx.xr.scenecore.scene
import com.tomdroid.auramediaplayer.cinema.CinemaMessage.Event
import com.tomdroid.auramediaplayer.cinema.CinemaMessage.Intent
import com.tomdroid.auramediaplayer.cinema.depth.DepthVideoOutput
import com.tomdroid.auramediaplayer.cinema.depth.DepthVideoStatus
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerStatus
import com.tomdroid.auramediaplayer.playerui.R as PlayerR
import com.tomdroid.auramediaplayer.playerui.TrackList
import com.tomdroid.auramediaplayer.playerui.WindowPlayer
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val HAND_PERMISSION = "android.permission.HAND_TRACKING"
private const val ROOM_PERMISSION = "android.permission.SCENE_UNDERSTANDING_COARSE"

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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val description = stringResource(R.string.video_screen)
    val hasVideo = playback.title != null
    val capabilities = LocalSpatialCapabilities.current
    val hasSpatialVideo = capabilities.isContent3dEnabled
    val documentUri = playback.documentUri
    val opening = playback.openSequence
    val movie = remember(documentUri, opening) { documentUri?.let { CinemaMovie(it, opening) } }
    val movieReady = state.movie == movie
    val configuration = state.configuration.takeIf { movieReady } ?: CinemaConfiguration()
    val audioMode = configuration.audio
    val generatedDepth = configuration.generatedDepth
    var depthStrength by remember(state.interaction.depthStrength) {
        androidx.compose.runtime.mutableFloatStateOf(state.interaction.depthStrength)
    }
    var depthStatus by remember { mutableStateOf(DepthVideoStatus.OFF) }
    LaunchedEffect(movie) { cinema.accept(Event.Opened(movie)) }
    val metersPerDp = session.scene.virtualPixelDensity.convertPixelsToMeters(LocalDensity.current.density)
    val fitWidth = maxOf(1.15f, 880f * metersPerDp)
    var screen by remember(session) { mutableStateOf<SpatialScreen?>(null) }
    val panel = state.panel
    val moreOpen = panel != CinemaPanel.Toolbar
    val preferencesOpen = panel == CinemaPanel.Preferences
    fun showPanel(panel: CinemaPanel) = cinema.accept(Intent.ShowPanel(panel))
    val pinchOnly = state.interaction.pinchOnly
    var isClear by remember { mutableStateOf(false) }
    var resumeAfterClear by remember { mutableStateOf(false) }
    var handPermission by remember { mutableStateOf(context.hasPermission(HAND_PERMISSION)) }
    val palmEnabled = state.interaction.palmEnabled && handPermission
    var holdMillis by remember(state.interaction.holdMillis) { mutableIntStateOf(state.interaction.holdMillis) }
    var trackingAttempted by remember(session, handPermission) { mutableStateOf(false) }
    var handControls by remember { mutableStateOf<HandControls?>(null) }
    var notice by remember { mutableStateOf<Int?>(null) }
    var pendingPalm by remember { mutableStateOf(false) }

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
                    initialAspectRatio = playback.eyeAspect,
                    description = description,
                    pinchOnly = pinchOnly,
                )
            }.onFailure { Log.w("AuraScreen", "Could not create spatial video", it) }.getOrNull()
                ?.apply {
                    setFollow(state.interaction.follow)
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
    val currentScreen = screen
    CinemaAudio(session, currentScreen.takeUnless { isClear }, playback, audioMode, capabilities.isSpatialAudioEnabled) {
        if (movie != null) cinema.accept(Event.AudioChanged(movie, audioMode, it))
    }
    androidx.compose.runtime.SideEffect { currentScreen?.revealOnPinchOnly = pinchOnly }
    DisposableEffect(currentScreen, movie) {
        currentScreen?.onOverlayDismiss = { cinema.accept(Event.OverlayDismissed) }
        currentScreen?.onCenterConfirmed = { cinema.accept(Event.CenterConfirmed) }
        if (currentScreen != null && movie != null) {
            currentScreen.onPlacementCommitted = { cinema.accept(Event.PlacementCommitted(movie, it)) }
            if (configuration.placement == null) {
                cinema.accept(Event.PlacementCommitted(movie, currentScreen.placement(TheaterProfile.THEATER)))
            }
        }
        onDispose {
            currentScreen?.onPlacementCommitted = null
            currentScreen?.onOverlayDismiss = null
            currentScreen?.onCenterConfirmed = null
        }
    }
    fun commitPlacement() {
        val target = currentScreen ?: return
        val opened = movie ?: return
        cinema.accept(Event.PlacementCommitted(opened, target.placement()))
    }

    fun applyLayout(placement: CinemaPlacement, audio: CinemaAudioMode? = null) {
        val target = currentScreen ?: return
        val opened = movie ?: return
        if (target.pinning) return
        target.selectSeat(placement.seat, reframe = true)
        target.resize(placement.shape.scale)
        target.bend(placement.shape.horizontal)
        target.bendVertically(placement.shape.vertical)
        cinema.accept(Event.LayoutApplied(opened, target.placement(placement.profile), audio))
    }

    LaunchedEffect(currentScreen, state.awaitingCenter) {
        if (state.awaitingCenter) currentScreen?.beginCenter()
        else currentScreen?.cancelCenter()
    }
    LaunchedEffect(currentScreen, playback.cues) { currentScreen?.setCaptions(playback.cues) }
    var controlPanelReady by remember(currentScreen) { mutableStateOf<Boolean?>(null) }
    val compareIn2d = movieReady && state.compareIn2d
    val canCompare = movieReady && generatedDepth && !playback.stereo.sideBySide && depthStatus == DepthVideoStatus.ON
    val compare = {
        if (movie != null) cinema.accept(Intent.ToggleDepthComparison(movie))
    }
    DepthVideoOutput(currentScreen.takeUnless { controlPanelReady == false }, playback,
        generatedDepth, depthStrength, compareIn2d, configuration.depthSynthesis) { depthStatus = it }
    LaunchedEffect(currentScreen, playback.stereo, playback.eyeAspect) {
        currentScreen?.setStereo(playback.stereo)
        currentScreen?.setAspectRatio(playback.eyeAspect)
    }
    LaunchedEffect(currentScreen, movie) {
        handControls?.resetGrab()
        currentScreen?.prepareForVideo()
        delay(900)
        currentScreen?.useLaunchPanelIfUntracked()
    }
    val showVideo = !isClear && playback.error == null && controlPanelReady != false
    LaunchedEffect(currentScreen, showVideo) {
        currentScreen?.show(showVideo)
    }
    LaunchedEffect(currentScreen, trackingAttempted, handPermission, handControls, showVideo) {
        currentScreen?.setHandAdjustment(!showVideo || handControls != null || (handPermission && !trackingAttempted))
    }

    val toggleClearView: () -> Unit = {
        if (isClear) {
            isClear = false
            if (resumeAfterClear) playback.play()
            resumeAfterClear = false
        } else {
            resumeAfterClear = playback.wantsToPlay && !playback.ended && playback.error == null
            playback.pause()
            isClear = true
        }
        handControls?.waitForLookAway()
    }
    BackHandler(enabled = isClear || currentScreen != null) {
        if (isClear) toggleClearView()
        currentScreen?.let { target ->
            if (state.awaitingCenter) {
                cinema.accept(Intent.CancelCenter)
                target.cancelCenter()
                target.recallControls()
            } else if (target.controlsRecalled && target.controlsInteractive) {
                target.hideControls()
            } else {
                showPanel(CinemaPanel.Options)
                target.recallControls()
            }
        }
    }

    fun savePalmShortcut(enabled: Boolean) {
        cinema.accept(CinemaSetting.PalmShortcut(enabled))
    }

    val requestHands = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        handPermission = granted
        notice = if (granted) null else R.string.hand_permission_denied
        if (granted && pendingPalm) savePalmShortcut(true)
        pendingPalm = false
    }

    fun pin(target: SpatialScreen?) {
        if (target == null) return
        scope.launch {
            target.setFollow(false)
            cinema.accept(CinemaSetting.Follow(false))
            notice = if (target.pin()) null else R.string.pin_failed
        }
    }

    val requestPin = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) pin(currentScreen) else notice = R.string.pin_permission_denied
    }

    val onPin: () -> Unit = {
        notice = null
        when {
            currentScreen?.pinned == true -> currentScreen.unpin()
            context.hasPermission(ROOM_PERMISSION) -> pin(currentScreen)
            else -> requestPin.launch(ROOM_PERMISSION)
        }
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

    val toolbarWidth = 620.dp
    val status = playback.error ?: notice?.let { stringResource(it) }
        ?: if (playback.audioUnavailable) stringResource(PlayerR.string.error_audio_codec) else null
    val barHeight = when {
        moreOpen -> 345.dp
        handPermission && status == null -> 132.dp
        else -> 176.dp
    }
    val needsHead = currentScreen != null
    val needsHands = handPermission && currentScreen != null
    val onClear by rememberUpdatedState(toggleClearView)
    val viewport by rememberUpdatedState(currentScreen)
    val gestureTarget by rememberUpdatedState(currentScreen?.takeIf { showVideo && !it.pinning })
    val hold by rememberUpdatedState(holdMillis)
    val palmLook by rememberUpdatedState(palmEnabled && currentScreen != null)
    LaunchedEffect(session, needsHands, needsHead) {
        if (!needsHands && !needsHead) return@LaunchedEffect
        val oldConfig = session.config
        val tracking = startTracking(session, needsHands, needsHead) ?: run {
            if (needsHands) notice = R.string.hand_unavailable
            startTracking(session, needsHands = false, needsHead = needsHead)
        }
        trackingAttempted = true
        if (tracking == null) {
            notice = R.string.head_tracking_unavailable
            return@LaunchedEffect
        }
        try {
            handControls = tracking.hands
            Log.d("AuraHands", "System pinch input enabled, hand joints enabled=${tracking.hands.jointsEnabled}")
            session.state.collect {
                val frameMillis = SystemClock.uptimeMillis()
                val head = tracking.device?.state?.value
                    ?.takeIf { it.trackingState == TrackingState.TRACKING }?.devicePose
                val perception = session.scene.perceptionSpace
                val activity = session.scene.activitySpace
                val headInActivity = head?.let { perception.transformPoseTo(it, activity) }
                // The screen and its controls share the same pose before input is projected.
                val target = viewport
                val launchTarget = if (target?.readyForGestures == false && head != null) {
                    perception.transformPoseTo(centeredCinemaPose(head), activity)
                } else null
                target?.updateView(headInActivity, launchTarget, frameMillis)
                tracking.hands.update(
                    frameMillis, gestureTarget?.takeIf { it.readyForGestures }, { perception.transformPoseTo(it, activity) }, palmLook, head, headInActivity,
                    hold.toLong(), onClear,
                )
            }
        } finally {
            tracking.hands.resetGrab()
            handControls = null
            trackingAttempted = false
            runCatching { session.configure(oldConfig) }
        }
    }

    LaunchedEffect(currentScreen, currentScreen?.following, isClear) {
        val target = currentScreen ?: return@LaunchedEffect
        while (target.following && !isClear) {
            androidx.compose.runtime.withFrameNanos { target.renderFollow(it / 1_000_000L) }
        }
    }
    val keepControls = moreOpen || (!pinchOnly && status != null)
    LaunchedEffect(currentScreen, currentScreen?.controlsAnimating, keepControls, isClear) {
        val target = currentScreen ?: return@LaunchedEffect
        while (!isClear) {
            if (target.controlsAnimating) {
                androidx.compose.runtime.withFrameNanos { target.updateControlsVisibility(keepControls) }
            } else {
                target.updateControlsVisibility(keepControls)
                if (!target.controlsAnimating) delay(120)
            }
        }
    }

    val onPalmChange: (Boolean) -> Unit = { enabled ->
        notice = null
        if (!enabled || handPermission) {
            savePalmShortcut(enabled)
        } else {
            pendingPalm = true
            requestHands.launch(HAND_PERMISSION)
        }
    }
    if (currentScreen == null || controlPanelReady == false) {
        if (creationFinished) WindowPlayer(playback, onOpen, onFullSpace = null, onMusic = onMusic,
            onMacMedia = onMacMedia, onPhotos = onPhotos)
    } else {
        if (controlPanelReady == true) {
            DisposableEffect(session, currentScreen) {
                val mainPanel = session.scene.mainPanelEntity
                val wasEnabled = mainPanel.isEnabled()
                mainPanel.setEnabled(false)
                onDispose { mainPanel.setEnabled(wasEnabled) }
            }
        }
        if (!isClear) {
            VideoControlPanel(currentScreen, toolbarWidth, barHeight, moreOpen, { controlPanelReady = it }) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
                        if (panel == CinemaPanel.Recents) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Recent videos", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                                TextButton(onClick = currentScreen::hideControls) { Text(stringResource(R.string.hide_controls)) }
                            }
                            com.tomdroid.auramediaplayer.playerui.RecentVideos(playback, onSelected = {
                                showPanel(CinemaPanel.Toolbar)
                            }, modifier = Modifier.weight(1f))
                        } else if (panel is CinemaPanel.Tracks) {
                            TextButton(onClick = currentScreen::hideControls, modifier = Modifier.align(Alignment.End)) {
                                Text(stringResource(R.string.hide_controls))
                            }
                            TrackList(playback, panel.type, onDone = { showPanel(CinemaPanel.Toolbar) })
                        } else if (!moreOpen) {
                            PlaybackBar(
                                playback = playback,
                                following = currentScreen.following,
                                onCenter = {
                                    handControls?.resetGrab()
                                    if (handControls != null) {
                                        cinema.accept(Intent.BeginCenter)
                                    } else {
                                        currentScreen.recenter(useCurrentView = true)
                                    }
                                },
                                placementEnabled = !currentScreen.pinning,
                                onFollow = {
                                    notice = null
                                    currentScreen.setFollow(!currentScreen.following)
                                    cinema.accept(CinemaSetting.Follow(currentScreen.following))
                                },
                                onOpen = onOpen,
                                onTracks = { showPanel(CinemaPanel.Tracks(it)) },
                                onMore = { showPanel(CinemaPanel.Options) },
                                onHide = currentScreen::hideControls,
                                compareIn2d = compareIn2d,
                                onCompare = compare.takeIf { canCompare },
                            )
                            if (!handPermission) {
                                TextButton(onClick = { requestHands.launch(HAND_PERMISSION) }) {
                                    Text(stringResource(R.string.enable_hands))
                                }
                            } else if (status != null) {
                                Text(status, style = MaterialTheme.typography.bodyMedium)
                            }
                        } else {
                            Row(
                                Modifier.fillMaxWidth().height(48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (preferencesOpen) {
                                    TextButton(onClick = { showPanel(CinemaPanel.Options) }) {
                                        Text(stringResource(R.string.back_to_controls))
                                    }
                                } else {
                                    TextButton(onClick = onPin, enabled = !currentScreen.pinning) {
                                        val label = when {
                                            currentScreen.pinning -> R.string.pinning
                                            currentScreen.pinned -> R.string.unpin
                                            else -> R.string.pin_short
                                        }
                                        Text(stringResource(label))
                                    }
                                    TextButton(onClick = toggleClearView) { Text(stringResource(R.string.clear_view)) }
                                    TextButton(onClick = onMusic) { Text(stringResource(PlayerR.string.music)) }
                                    TextButton(onClick = { showPanel(CinemaPanel.Recents) }) { Text("Recents") }
                                    TextButton(onClick = { showPanel(CinemaPanel.Preferences) }) { Text(stringResource(R.string.preferences)) }
                                }
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = currentScreen::hideControls) { Text(stringResource(R.string.hide_controls)) }
                            }
                            HorizontalDivider()
                            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (preferencesOpen) {
                                    Text(stringResource(R.string.overlay_trigger))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        for (pinch in listOf(false, true)) {
                                            FilterChip(selected = pinchOnly == pinch, onClick = {
                                                cinema.accept(CinemaSetting.OverlayOnPinch(pinch))
                                            }, label = { Text(stringResource(if (pinch) R.string.hand_pinch else R.string.hand_detected)) })
                                        }
                                    }
                                    GestureSwitch(R.string.palm_shortcut, palmEnabled, onChange = onPalmChange)
                                    if (palmEnabled) {
                                        ValueSlider(
                                            R.string.palm_hold,
                                            stringResource(R.string.hold_seconds, holdMillis / 1000f),
                                            holdMillis.toFloat(), 500f..3000f, steps = 9,
                                            onChange = { holdMillis = it.roundToInt() },
                                            onFinished = { cinema.accept(CinemaSetting.PalmHold(holdMillis)) },
                                        )
                                        Hint(R.string.palm_hint)
                                    }
                                    TextButton(onClick = { session.scene.requestHomeSpace() }) {
                                        Text(stringResource(R.string.switch_to_home_space))
                                    }
                                } else {
                                    onMacMedia?.let { TextButton(onClick = it) { Text("Mac media") } }
                                    onPhotos?.let { TextButton(onClick = it) { Text(stringResource(PlayerR.string.open_photos)) } }
                                    DepthOptions(generatedDepth, depthStrength, playback.stereo.sideBySide, depthStatus, onEnabled = {
                                        if (movie != null) cinema.accept(Intent.SetDepth(movie, it))
                                    }, onStrength = { depthStrength = it }, onStrengthFinished = {
                                        cinema.accept(CinemaSetting.DepthStrength(depthStrength))
                                    }, compareIn2d = compareIn2d, onCompare = compare.takeIf { canCompare },
                                        synthesis = configuration.depthSynthesis, onSynthesis = {
                                            if (movie != null) cinema.accept(Intent.SelectDepthSynthesis(movie, it))
                                        })
                                    CinemaPresetOptions(
                                        currentScreen, state.presets, audioMode, configuration.placement?.profile,
                                        onAudio = { if (movie != null) cinema.accept(Intent.SetAudio(movie, it)) },
                                        onProfile = {
                                            val shape = it.shape(currentScreen.widthInMeters / currentScreen.scale)
                                            applyLayout(CinemaPlacement(shape, it.seat, it))
                                        },
                                        onSeat = { seat ->
                                            if (currentScreen.seat != seat) {
                                                applyLayout(currentScreen.placement(configuration.placement?.profile).copy(seat = seat))
                                            }
                                        },
                                        onPreset = { applyLayout(CinemaPlacement(it.shape, it.seat), it.audio) },
                                        accept = { cinema.accept(Intent.EditPreset(it)) },
                                    )
                                    if (state.audioStatus == SpeakerStatus.UNAVAILABLE) {
                                        Text("Spatial output is unavailable for this track or audio device. Using device audio.",
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                    StereoOptions(playback)
                                    ScreenOptions(currentScreen, ::commitPlacement)
                                    Hint(R.string.curve_gesture_hint)
                                    status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun Context.hasPermission(permission: String) =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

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
