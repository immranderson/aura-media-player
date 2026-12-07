package com.tomdroid.auramediaplayer.cinema

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tomdroid.auramediaplayer.cinema.CinemaMessage.Event
import com.tomdroid.auramediaplayer.cinema.CinemaMessage.Intent
import com.tomdroid.auramediaplayer.cinema.depth.DepthVideoStatus
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import com.tomdroid.auramediaplayer.playerui.R as PlayerR
import com.tomdroid.auramediaplayer.playerui.RecentVideos
import com.tomdroid.auramediaplayer.playerui.SeekBar
import com.tomdroid.auramediaplayer.playerui.TrackList
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerStatus

internal data class CinemaPanelControls(
    val palmEnabled: Boolean,
    val holdMillis: Int,
    val depthStrength: Float,
    val depthStatus: DepthVideoStatus,
    val showing3d: Boolean,
    val canToggleDepth: Boolean,
    val notice: String?,
)

internal data class CinemaPanelNavigation(
    val openVideo: () -> Unit,
    val openMusic: () -> Unit,
    val openMac: (() -> Unit)?,
    val openPhotos: (() -> Unit)?,
    val requestHomeSpace: () -> Unit,
)

@Composable
internal fun CinemaControlContent(
    currentScreen: SpatialScreen,
    playback: LocalPlayback,
    movie: CinemaMovie?,
    state: CinemaState,
    configuration: CinemaConfiguration,
    roomSetups: RoomSetupViewModel,
    controls: CinemaPanelControls,
    navigation: CinemaPanelNavigation,
    permissions: CinemaPermissionActions,
    send: (CinemaMessage) -> Unit,
    toggleClearView: () -> Unit,
    startCenter: () -> Unit,
    clearNotice: () -> Unit,
    changeHoldMillis: (Int) -> Unit,
    changeDepthStrength: (Float) -> Unit,
    commitDepthStrength: () -> Unit,
) {
    val panel = state.panel
    val status = controls.notice
    val toggleDepth = {
        if (movie != null) send(Intent.ToggleToolbarDepth(movie, controls.depthStatus == DepthVideoStatus.UNAVAILABLE))
    }
    fun showPanel(next: CinemaPanel) = send(Intent.ShowPanel(next))
    fun commitPlacement() {
        if (movie != null) send(Event.PlacementCommitted(movie, currentScreen.placement()))
    }

    fun applyLayout(placement: CinemaPlacement, audio: CinemaAudioMode? = null, depth: CinemaPresetDepth? = null) {
        if (movie == null || currentScreen.pinning) return
        currentScreen.selectSeat(placement.seat, reframe = true)
        currentScreen.resize(placement.shape.scale)
        currentScreen.bend(placement.shape.horizontal)
        currentScreen.bendVertically(placement.shape.vertical)
        send(Event.LayoutApplied(movie, currentScreen.placement(placement.profile), audio, depth))
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
            if (panel == CinemaPanel.Recents) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Recent videos", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = currentScreen::hideControls) { Text(stringResource(R.string.hide_controls)) }
                }
                RecentVideos(playback, onSelected = {
                    showPanel(CinemaPanel.Toolbar)
                }, modifier = Modifier.weight(1f))
            } else if (panel is CinemaPanel.Tracks) {
                TextButton(onClick = currentScreen::hideControls, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(R.string.hide_controls))
                }
                TrackList(playback, panel.type, onDone = { showPanel(CinemaPanel.Toolbar) })
            } else if (panel == CinemaPanel.Toolbar) {
                PlaybackBar(
                    following = currentScreen.following,
                    onCenter = startCenter,
                    placementEnabled = !currentScreen.pinning,
                    onFollow = {
                        clearNotice()
                        currentScreen.setFollow(!currentScreen.following)
                        send(CinemaSetting.Follow(currentScreen.following))
                    },
                    onOpen = navigation.openVideo,
                    onTracks = { showPanel(CinemaPanel.Tracks(it)) },
                    onMore = { showPanel(CinemaPanel.Options) },
                    onHide = currentScreen::hideControls,
                    showing3d = controls.showing3d,
                    onToggleDepth = toggleDepth.takeIf { controls.canToggleDepth },
                    seekBar = { SeekBar(playback, it, largeTarget = true) },
                    playButton = {
                        val label = when {
                            playback.ended -> PlayerR.string.replay
                            playback.wantsToPlay -> PlayerR.string.pause
                            else -> PlayerR.string.play
                        }
                        CinemaTransportButton(stringResource(label), playback.error == null, playback::togglePlayback)
                    },
                    skips = {
                        CinemaTransportButton("−10 s", playback.seekable) { playback.seekTo(playback.audioPosition - 10000) }
                        CinemaTransportButton("+10 s", playback.seekable) { playback.seekTo(playback.audioPosition + 10000) }
                    },
                )
                com.tomdroid.auramediaplayer.playerui.UpcomingEpisode(playback)
                if (!permissions.handsAllowed) {
                    WristRotationPermission(permissions.requestHands)
                } else if (status != null) {
                    Text(status, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                CinemaOptionsPanel(
                    panel = panel,
                    pinning = currentScreen.pinning,
                    pinned = currentScreen.pinned,
                    onPanel = ::showPanel,
                    onPin = permissions.toggleRoomPin,
                    onClear = toggleClearView,
                    onMusic = navigation.openMusic,
                    onHide = currentScreen::hideControls,
                ) {
                    if (!permissions.handsAllowed) WristRotationPermission(permissions.requestHands)
                    if (panel == CinemaPanel.Preferences) {
                        CinemaPreferencesContent(
                            pinchOnly = state.interaction.pinchOnly,
                            holdMillis = controls.holdMillis,
                            onHoldChange = changeHoldMillis,
                            palmEnabled = controls.palmEnabled,
                            onPalmChange = permissions.setPalmShortcut,
                            onSetting = send,
                            onHomeSpace = navigation.requestHomeSpace,
                        )
                    } else {
                        com.tomdroid.auramediaplayer.playerui.OpenSeriesFolder(playback)
                        navigation.openMac?.let { TextButton(onClick = it) { Text("Mac media") } }
                        navigation.openPhotos?.let { TextButton(onClick = it) { Text(stringResource(PlayerR.string.open_photos)) } }
                        DepthOptions(configuration.generatedDepth, controls.depthStrength, playback.stereo.sideBySide, controls.depthStatus, onEnabled = {
                            if (movie != null) send(Intent.SetDepth(movie, it))
                        }, onStrength = changeDepthStrength, onStrengthFinished = commitDepthStrength,
                            showing3d = controls.showing3d, onToggleDepth = toggleDepth.takeIf { controls.canToggleDepth },
                            synthesis = configuration.depthSynthesis, onSynthesis = {
                                if (movie != null) send(Intent.SelectDepthSynthesis(movie, it))
                            }, model = configuration.depthModel, onModel = {
                                if (movie != null) send(Intent.SelectDepthModel(movie, it))
                            })
                        RoomSetupControls(currentScreen, roomSetups) { send(CinemaSetting.Follow(false)); applyLayout(it) }
                        CinemaPresetOptions(
                            currentScreen.controls(), state.presets, configuration.audio, configuration.placement?.profile,
                            onAudio = { if (movie != null) send(Intent.SetAudio(movie, it)) },
                            onProfile = {
                                val shape = it.shape(currentScreen.widthInMeters / currentScreen.scale)
                                applyLayout(CinemaPlacement(shape, it.seat, it))
                            },
                            onSeat = { seat ->
                                if (currentScreen.seat != seat) {
                                    applyLayout(currentScreen.placement(configuration.placement?.profile).copy(seat = seat))
                                }
                            },
                            onPreset = { applyLayout(CinemaPlacement(it.shape, it.seat), it.audio, it.depth) },
                            accept = { send(Intent.EditPreset(it)) },
                            depth = configuration.presetDepth.copy(strength = controls.depthStrength),
                        )
                        if (state.audioStatus == SpeakerStatus.UNAVAILABLE) {
                            Text("Spatial output is unavailable for this track or audio device. Using device audio.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        StereoOptions(playback)
                        ScreenOptions(
                            currentScreen.controls(), currentScreen::resize, currentScreen::bend,
                            currentScreen::bendVertically, ::commitPlacement,
                        )
                        Hint(R.string.curve_gesture_hint)
                        status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
        }
    }
}


@Composable
private fun WristRotationPermission(requestHands: () -> Unit) {
    TextButton(onClick = requestHands) { Text(stringResource(R.string.enable_hands)) }
}

@Composable
internal fun CinemaTransportButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalButton(onClick, Modifier.size(84.dp, 72.dp), enabled = enabled, contentPadding = PaddingValues(4.dp)) {
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}
