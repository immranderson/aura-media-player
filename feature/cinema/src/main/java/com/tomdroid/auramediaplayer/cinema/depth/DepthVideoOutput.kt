package com.tomdroid.auramediaplayer.cinema.depth

import android.util.Log
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.scenecore.SurfaceEntity
import com.tomdroid.auramediaplayer.cinema.DepthModel
import com.tomdroid.auramediaplayer.cinema.DepthSynthesis
import com.tomdroid.auramediaplayer.cinema.SpatialScreen
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

internal enum class DepthVideoStatus { OFF, STARTING, ON, UNAVAILABLE }

@Composable
internal fun DepthVideoOutput(
    screen: SpatialScreen?,
    playback: LocalPlayback,
    enabled: Boolean,
    strength: Float,
    compareIn2d: Boolean,
    synthesis: DepthSynthesis,
    model: DepthModel,
    retry: Int = 0,
    onStatus: (DepthVideoStatus) -> Unit,
) {
    val context = LocalContext.current
    val report by rememberUpdatedState(onStatus)
    val latestStrength by rememberUpdatedState(strength)
    val aspect = playback.eyeAspect
    val sourceIsStereo = playback.stereo.sideBySide
    val generated = enabled && !sourceIsStereo
    var bridge by remember(screen) { mutableStateOf<StereoVideoBridge?>(null) }

    LaunchedEffect(bridge, playback.documentUri, playback.audioRevision, playback.playing, model) {
        val renderer = bridge ?: return@LaunchedEffect
        val uri = playback.documentUri?.let(android.net.Uri::parse)?.takeIf { it.isLocalMovie() } ?: return@LaunchedEffect
        if (!playback.playing) return@LaunchedEffect
        try {
            LocalCutPreview(context.applicationContext, uri, model, aspect).use { worker ->
                while (true) {
                    worker.next(playback.audioPosition)?.let { renderer.offerPreview(it, playback.audioPosition) }
                    kotlinx.coroutines.delay(320)
                }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) { Log.i("CinemaDepth", "Local depth preview unavailable", error) }
    }

    LaunchedEffect(bridge, compareIn2d, synthesis, playback.playing) {
        bridge?.setPresentation(compareIn2d, paused = !playback.playing, synthesis = synthesis)
    }
    LaunchedEffect(bridge, strength, playback.playing) {
        bridge?.setStrength(strength * .03f, paused = !playback.playing)
    }
    LaunchedEffect(bridge, playback.audioRevision) { bridge?.resetDepth() }

    // For ordinary playback the aspect is handled by the existing movie surface.
    LaunchedEffect(screen, generated, aspect.takeIf { generated }, model.takeIf { generated }, retry) {
        val target = screen ?: return@LaunchedEffect
        val direct = target.surface
        playback.cinemaOutput(direct, attached = true)
        report(if (generated) DepthVideoStatus.STARTING else DepthVideoStatus.OFF)
        var directAttached = true
        fun detachDirect() {
            if (directAttached) {
                playback.cinemaOutput(direct, attached = false)
                directAttached = false
            }
        }
        var decoderSurface: Surface? = null
        var node: SurfaceEntity? = null
        try {
            if (!generated) awaitCancellation()
            coroutineScope {
                val ratio = aspect.coerceIn(.25f, 4f)
                val height = minOf(900, (1600 / ratio).roundToInt())
                val eyeWidth = (height * ratio).roundToInt()
                val width = eyeWidth * 2
                val output = target.createGeneratedVideo(IntSize2d(width, height)).also { node = it }
                val renderer = StereoVideoBridge(context, this, output.getSurface(), width, height, model)
                try {
                    renderer.setStrength(latestStrength * .03f)
                    val input = renderer.start().also { decoderSurface = it }
                    bridge = renderer
                    playback.cinemaOutput(input, attached = true)
                    directAttached = false
                    // Paused videos can take time to deliver a frame to a replacement surface.
                    // Show the last mono picture until the converter has a valid stereo buffer.
                    if (playback.playing) {
                        check(withTimeoutOrNull(5000L) { renderer.awaitFirstFrame() } != null) {
                            "The decoder did not reach the stereo surface"
                        }
                    } else {
                        renderer.awaitFirstFrame()
                    }
                    target.revealGeneratedVideo(output)
                    report(DepthVideoStatus.ON)
                    renderer.awaitFailure()
                } finally {
                    decoderSurface?.let { playback.cinemaOutput(it, attached = false) }
                    detachDirect()
                    if (bridge === renderer) bridge = null
                    renderer.close()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w("CinemaDepth", "Restoring direct movie playback after depth conversion failed", failure)
            node?.let(target::removeGeneratedVideo)
            node = null
            playback.cinemaOutput(direct, attached = true)
            directAttached = true
            report(DepthVideoStatus.UNAVAILABLE)
            awaitCancellation()
        } finally {
            node?.let(target::removeGeneratedVideo)
            detachDirect()
        }
    }
}
