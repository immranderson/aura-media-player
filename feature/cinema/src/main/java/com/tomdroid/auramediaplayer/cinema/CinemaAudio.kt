package com.tomdroid.auramediaplayer.cinema

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerClock
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerRoute
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerStatus
import com.tomdroid.auramediaplayer.spatialaudio.TerrariumSpeaker
import com.tomdroid.auramediaplayer.spatialaudio.runSpatialAudio
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal enum class CinemaAudioMode(val title: String) { DEVICE("Device"), SCREEN("From screen"), SURROUND("Surround") }

@Composable
internal fun CinemaAudio(
    session: Session,
    screen: SpatialScreen?,
    playback: LocalPlayback,
    mode: CinemaAudioMode,
    supported: Boolean,
    status: (SpeakerStatus) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val report by rememberUpdatedState(status)
    LaunchedEffect(session, screen, playback, mode, supported, lifecycle) {
        if (mode == CinemaAudioMode.DEVICE || screen == null) {
            report(SpeakerStatus.OFF)
            return@LaunchedEffect
        }
        if (!supported) {
            report(SpeakerStatus.UNAVAILABLE)
            return@LaunchedEffect
        }
        fun layout(width: Float, seat: CinemaSeat) = if (mode == CinemaAudioMode.SCREEN) listOf(
            SpeakerRoute.MIX to Vector3.Zero,
            SpeakerRoute.SCREEN_LEFT to Vector3(-width * .42f, 0f, 0f),
            SpeakerRoute.SCREEN_RIGHT to Vector3(width * .42f, 0f, 0f),
        )
            else listOf(
                SpeakerRoute.LEFT to Vector3(-width * .42f, 0f, 0f),
                SpeakerRoute.RIGHT to Vector3(width * .42f, 0f, 0f),
                SpeakerRoute.CENTER to Vector3.Zero,
                SpeakerRoute.LFE to Vector3(0f, -.5f, 0f),
                SpeakerRoute.SURROUND_LEFT to Vector3(seat.lateral - 1.5f, .2f, seat.distance + .55f),
                SpeakerRoute.SURROUND_RIGHT to Vector3(seat.lateral + 1.5f, .2f, seat.distance + .55f),
                SpeakerRoute.BACK_LEFT to Vector3(seat.lateral - .8f, .2f, seat.distance + 1.45f),
                SpeakerRoute.BACK_RIGHT to Vector3(seat.lateral + .8f, .2f, seat.distance + 1.45f),
            )
        val emitters = mutableListOf<Entity>()
        try {
            val targets = layout(screen.widthInMeters, screen.seat).map { (route, position) ->
                val emitter = screen.createAudioEmitter(route.label, Pose(position))
                emitters.add(emitter)
                TerrariumSpeaker(emitter, route)
            }
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                coroutineScope {
                    val placement = launch {
                        snapshotFlow { layout(screen.widthInMeters, screen.seat) }.collect { routes ->
                            routes.forEachIndexed { index, (_, position) -> emitters[index].setPose(Pose(position)) }
                        }
                    }
                    try {
                        runSpatialAudio(session, playback.decodedAudio.input, playback.decodedAudio.epoch,
                            { SpeakerClock(playback.audioPosition, playback.playing, playback.audioRevision) },
                            playback::useSpatialOutput, MutableStateFlow(targets), report,
                            acceptedChannelCounts = if (mode == CinemaAudioMode.SURROUND) setOf(6, 8) else null,
                            routeForChannels = { route, channels ->
                                if (mode == CinemaAudioMode.SCREEN) {
                                    val stereo = channels == 2 || channels == 6 || channels == 8
                                    if (stereo) route != SpeakerRoute.MIX else route == SpeakerRoute.MIX
                                } else channels != 6 || (route != SpeakerRoute.BACK_LEFT && route != SpeakerRoute.BACK_RIGHT)
                            })
                    } finally { placement.cancel() }
                }
            }
        } finally {
            emitters.forEach { runCatching { it.parent = null } }
            report(SpeakerStatus.OFF)
        }
    }
}
