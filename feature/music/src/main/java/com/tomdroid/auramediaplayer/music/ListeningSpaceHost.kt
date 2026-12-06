package com.tomdroid.auramediaplayer.music

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.xr.arcore.RenderViewpoint
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.scene
import kotlinx.coroutines.delay

@Composable
internal fun ListeningSpaceHost(
    session: Session?,
    music: MusicViewModel,
    listening: ListeningSpaceViewModel,
    state: ListeningState,
    visual: ListeningScene,
    onVideo: () -> Unit,
    content: @Composable (inSpace: Boolean, ready: Boolean) -> Unit,
) {
    val panel = state.presentation
    val capabilities = LocalSpatialCapabilities.current
    val inSpace = panel.fullSpace && session != null && capabilities.isContent3dEnabled
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val foreground = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val activeSpace = inSpace && foreground
    val mainPanel = session?.scene?.mainPanelEntity
    var controlPose by remember(session) { mutableStateOf<Pose?>(null) }
    var floatingReady by remember(session) { mutableStateOf(false) }
    val viewpoint = remember(session, activeSpace) {
        if (session != null && activeSpace) runCatching { RenderViewpoint.mono(session) }.getOrNull() else null
    }
    fun viewerPose(): Pose? {
        val scene = session?.takeIf { it.config.deviceTracking == DeviceTrackingMode.SPATIAL }?.scene ?: return null
        val pose = viewpoint?.state?.value?.pose ?: return null
        return runCatching { scene.perceptionSpace.transformPoseTo(pose, scene.activitySpace) }.getOrNull()
    }
    fun placeControls(): Pose? = viewerPose()?.let(::musicPanelInFrontOf)
        ?: runCatching { mainPanel?.getPose(Space.ACTIVITY) }.getOrNull()

    val recenter by rememberUpdatedState({ controlPose = placeControls() })
    val openVideo by rememberUpdatedState(onVideo)
    LaunchedEffect(session, listening) {
        listening.effects.collect { effect ->
            when (effect) {
                ListeningEffect.REQUEST_FULL_SPACE -> session?.scene?.requestFullSpace()
                ListeningEffect.REQUEST_HOME_SPACE -> {
                    runCatching { mainPanel?.setEnabled(true) }
                    session?.scene?.requestHomeSpace()
                }
                ListeningEffect.RECENTER_CONTROLS -> recenter()
                ListeningEffect.OPEN_VIDEO -> openVideo()
            }
        }
    }
    LaunchedEffect(panel.fullSpace, inSpace, foreground) {
        if (panel.fullSpace && !inSpace && foreground) {
            delay(6000)
            listening.accept(ListeningIntent.SpaceUnavailable)
        }
    }
    LaunchedEffect(session, activeSpace) { controlPose = if (activeSpace) placeControls() else null }

    val handleBack = {
        if (activeSpace && !panel.controlsVisible) Log.d("MusicSpace", "Back recalled the listening controls")
        listening.accept(ListeningIntent.Back(activeSpace))
    }
    BackHandler(enabled = foreground, onBack = handleBack)

    val terrariums = visual == ListeningScene.GARDEN
    var sceneReady by remember(session, activeSpace, terrariums) { mutableStateOf(false) }
    if (activeSpace && session != null) {
        val failure = { listening.accept(ListeningIntent.SpaceUnavailable) }
        if (terrariums) {
            TerrariumScene(
                session = session,
                music = music,
                gardens = state.gardens,
                placements = state.placements,
                layoutRevision = state.layoutRevision,
                panelPose = controlPose,
                listenerPose = ::viewerPose,
                spatialSound = state.spatialSound,
                canSpatialize = capabilities.isSpatialAudioEnabled,
                testRequest = state.speakerTest,
                onPlacement = { id, pose -> listening.accept(ListeningIntent.Place(id, state.layoutRevision, pose)) },
                onAudioStatus = { listening.accept(ListeningIntent.AudioStatus(it)) },
                onTap = { listening.accept(ListeningIntent.RevealControls) },
                ready = { sceneReady = true },
                onUnavailable = failure,
            )
        } else {
            SurroundScene(session, music, visual, panel.zoom, controlsOpen = panel.controlsVisible,
                ready = { sceneReady = true }, viewerPose = ::viewerPose, onUnavailable = failure)
        }
    }

    val floatingPose = controlPose.takeIf { activeSpace }
    val showFloating = floatingPose != null && floatingReady
    val hidingControls = activeSpace && !panel.controlsVisible
    val mainPanelAlpha = remember(mainPanel) { mainPanel?.getAlpha() ?: 1f }
    DisposableEffect(mainPanel) {
        val previous = mainPanel?.isEnabled()
        onDispose {
            if (previous != null) runCatching {
                mainPanel.setAlpha(mainPanelAlpha)
                mainPanel.setEnabled(previous)
            }
        }
    }
    SideEffect {
        if (mainPanel != null) {
            // Keep the Activity available for system Back while the panorama fills the view.
            val alpha = if (hidingControls) 0f else mainPanelAlpha
            val enabled = !showFloating || hidingControls
            if (mainPanel.getAlpha() != alpha) mainPanel.setAlpha(alpha)
            if (mainPanel.isEnabled() != enabled) mainPanel.setEnabled(enabled)
        }
    }
    val panelContent: @Composable () -> Unit = {
        if (hidingControls) {
            HiddenListeningControls(
                panel.zoom,
                onZoom = { if (!terrariums) listening.accept(ListeningIntent.Zoom(it)) },
                onReveal = { listening.accept(ListeningIntent.RevealControls) },
            )
        } else content(inSpace, sceneReady)
    }
    if (session != null && floatingPose != null) {
        MusicControlsPanel(session, floatingPose, ready = { floatingReady = it }, onBack = handleBack, content = panelContent)
    }
    if (!showFloating) panelContent()
}
