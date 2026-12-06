package com.tomdroid.auramediaplayer.music

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal data class SurroundPresentation(
    val scene: ListeningScene,
    val zoom: Float,
    val controls: Boolean,
    val campGeometry: Boolean,
    val audio: VisualAudio,
)

internal suspend fun renderSurround(
    surface: Surface,
    painter: SpacePainter,
    presentation: StateFlow<SurroundPresentation>,
    onFirstFrame: () -> Unit,
) {
    // Choreographer needs a Looper. The coroutine owns the renderer and its lifecycle.
    val renderThread = HandlerThread("Music panorama", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    try {
        withContext(Handler(renderThread.looper).asCoroutineDispatcher().immediate) {
            val choreographer = Choreographer.getInstance()
            val clock = VisualClock()
            val measureFrames = Log.isLoggable(ListeningFrameStats.TAG, Log.DEBUG)
            var previous: SurroundPresentation? = null
            var previousPosition = -1L
            var zoomLog = ln(presentation.value.zoom)
            var previousFrameTime = 0L
            var timing: ListeningFrameStats? = null
            while (true) {
                val frameNanos = choreographer.nextFrame()
                val sample = presentation.value
                val scene = sample.scene
                val audio = sample.audio
                val position = audio.positionAt(frameNanos)
                val hold = sample.controls && scene == ListeningScene.RESONANCE
                val previousHold = previous?.let { it.controls && it.scene == ListeningScene.RESONANCE } ?: false
                if (hold != previousHold) Log.d("MusicSpace", "Resonance panorama ${if (hold) "held for controls" else "released"}")
                val sceneChanged = scene != previous?.scene
                val beforeZoom = zoomLog
                val targetZoom = ln(sample.zoom)
                val elapsed = if (previousFrameTime == 0L) 16f else (frameNanos - previousFrameTime).coerceAtMost(100_000_000L) / 1_000_000f
                zoomLog = if (abs(targetZoom - beforeZoom) < .0009f) targetZoom
                    else beforeZoom + (targetZoom - beforeZoom) * (1f - exp(-elapsed / 78f))
                val zoomChanged = zoomLog != beforeZoom
                previousFrameTime = frameNanos
                val playingChanged = audio.playing != previous?.audio?.playing
                val visualTime = clock.advance(frameNanos / 1_000_000L, !hold && (audio.playing || audio.idle), audio.intensity.speed)
                val animating = !hold && (audio.playing || audio.idle || painter.settling || position != previousPosition || playingChanged)
                if (sceneChanged || playingChanged || sample.controls != previous?.controls) {
                    timing = if (measureFrames && audio.playing && !hold) ListeningFrameStats(scene, sample.controls) else null
                }
                if (sceneChanged || zoomChanged || sample.campGeometry != previous?.campGeometry || animating) {
                    val start = System.nanoTime()
                    val rhythm = audio.rhythmAt(position, scene.rhythm ?: RhythmStyle.COMET)
                    val canvas = surface.lockHardwareCanvas()
                    try {
                        if (previous == null) Log.d("MusicSpace", "Panorama buffer ${canvas.width} × ${canvas.height}")
                        painter.draw(canvas, visualTime, audio.frameAt(position), true, scene, exp(zoomLog), sample.campGeometry, rhythm)
                    } finally {
                        surface.unlockCanvasAndPost(canvas)
                    }
                    timing?.posted(start, System.nanoTime())
                }
                if (sceneChanged) Log.d("MusicSpace", "Rendered ${scene.title} in Full Space")
                if (previous == null) withContext(Dispatchers.Main.immediate) { onFirstFrame() }
                previous = sample
                previousPosition = position
                when {
                    !zoomChanged && (hold || (!audio.playing && !painter.settling && !audio.idle)) -> delay(66L)
                    sample.controls && (scene == ListeningScene.CAMP || scene == ListeningScene.AURORA) -> delay(22L)
                }
            }
        }
    } finally {
        renderThread.quitSafely()
    }
}

private suspend fun Choreographer.nextFrame(): Long = suspendCancellableCoroutine { continuation ->
    val callback = Choreographer.FrameCallback { time -> continuation.resume(time) }
    continuation.invokeOnCancellation { removeFrameCallback(callback) }
    postFrameCallback(callback)
}
