package com.tomdroid.auramediaplayer.music

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.InteractableComponent
import androidx.xr.scenecore.SurfaceEntity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.scene
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal class SpacePainter(context: Context) {
    private val shader = RuntimeShader(context.resources.openRawResource(R.raw.resonance).bufferedReader().use { it.readText() })
    private val motion = VisualMotion()
    val settling get() = motion.hasEnergy
    private val paint = Paint().apply { shader = this@SpacePainter.shader }

    fun draw(canvas: Canvas, position: Long, frame: AudioFrame, surround: Boolean, scene: ListeningScene, zoom: Float = 1f) {
        shader.setFloatUniform("size", canvas.width.toFloat(), canvas.height.toFloat())
        shader.setFloatUniform("zoom", zoom)
        shader.setFloatUniform("sceneId", scene.shaderId)
        shader.setFloatUniform("time", position / 1000f)
        val signal = motion.sample(frame, android.os.SystemClock.uptimeMillis())
        val bands = signal.levels
        val contour = signal.contour
        shader.setFloatUniform("audio", bands.bass, bands.mid, bands.high, bands.onset)
        shader.setFloatUniform("contour", contour.fundamental, contour.second, contour.third)
        shader.setFloatUniform("surround", if (surround) 1f else 0f)
        canvas.drawRect(0f, 0f, canvas.width.toFloat(), canvas.height.toFloat(), paint)
    }
}

@Composable
internal fun SpacePreview(music: MusicViewModel, scene: ListeningScene, modifier: Modifier) {
    val state by music.state.collectAsStateWithLifecycle()
    val selected by rememberUpdatedState(scene)
    AndroidView(modifier = modifier, factory = { context ->
        object : View(context) {
            private val painter = SpacePainter(context)
            override fun onDraw(canvas: Canvas) {
                val position = music.position
                painter.draw(canvas, position, music.audioFrame(position), false, selected)
                if ((music.state.value.playing || painter.settling) && isShown) postInvalidateDelayed(33)
            }
        }
    }, update = { view ->
        // Observe transport changes even when a paused preview has no frame callback scheduled.
        state.playing
        state.currentId
        selected
        state.seekRevision
        view.invalidate()
    })
}

@OptIn(ExperimentalSurfaceEntityPixelDimensionsApi::class)
@Composable
internal fun SurroundScene(
    session: Session,
    music: MusicViewModel,
    scene: ListeningScene, zoom: Float, controlsOpen: Boolean, onZoom: (Float) -> Unit, ready: () -> Unit,
    showControls: () -> Unit,
    onUnavailable: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val menuVisible by rememberUpdatedState(controlsOpen)
    val reveal by rememberUpdatedState(showControls)
    val failed by rememberUpdatedState(onUnavailable)
    val selected by rememberUpdatedState(scene)
    val magnification by rememberUpdatedState(zoom)
    val setZoom by rememberUpdatedState(onZoom)
    val onReady by rememberUpdatedState(ready)
    LaunchedEffect(session, lifecycle, music) {
        var node: SurfaceEntity? = null
        try {
            val panelPose = session.scene.mainPanelEntity.getPose(Space.ACTIVITY)
            val sphere = SurfaceEntity.create(session, shape = listeningPanorama(),
                stereoMode = SurfaceEntity.StereoMode.MONO,
                pose = Pose(rotation = panelPose.rotation), parent = session.scene.activitySpace)
            node = sphere
            // Keep the sharper forward view while reducing the total number of shaded pixels.
            sphere.setSurfacePixelDimensions(IntSize2d(2560, 1280))
            val gesture = ListeningGesture()
            var pointer: InputEvent.Pointer? = null
            sphere.addComponent(InteractableComponent.create(session) {
                val ray = it.direction - it.origin
                when (it.action) {
                    InputEvent.Action.DOWN -> if (pointer == null) {
                        pointer = it.pointerType
                        gesture.start(it.origin, ray, magnification)
                    }
                    InputEvent.Action.MOVE -> if (pointer == it.pointerType) setZoom(gesture.move(it.origin, ray))
                    InputEvent.Action.UP -> if (pointer == it.pointerType) {
                        setZoom(gesture.move(it.origin, ray))
                        pointer = null
                        if (gesture.isTap) reveal()
                    }
                    InputEvent.Action.CANCEL -> if (pointer == it.pointerType) pointer = null
                }
            })
            val surface = sphere.getSurface()
            val painter = SpacePainter(context)
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var previousPosition = -1L
                var previousPlaying: Boolean? = null
                var previousScene: ListeningScene? = null
                var previousZoom = 0f
                var visualTime = 0L
                var lastTick = android.os.SystemClock.uptimeMillis()
                var wasFrozen = true
                while (true) {
                    val now = android.os.SystemClock.uptimeMillis()
                    val frozen = menuVisible
                    val position = music.position
                    val idle = music.state.value.currentId == null
                    val playing = music.state.value.playing
                    val sceneToDraw = selected
                    val zoomToDraw = magnification
                    val previewChanged = sceneToDraw != previousScene || zoomToDraw != previousZoom
                    if (!frozen && !wasFrozen && (playing || idle)) visualTime += (now - lastTick).coerceAtMost(65L)
                    lastTick = now
                    wasFrozen = frozen
                    val animating = !frozen && (playing || idle || painter.settling || position != previousPosition || playing != previousPlaying)
                    if (previewChanged || animating) {
                        val frame = music.audioFrame(position)
                        withContext(Dispatchers.Default) {
                            val canvas = surface.lockHardwareCanvas()
                            try {
                                if (previousScene == null) {
                                    android.util.Log.d("MusicSpace", "Panorama buffer ${canvas.width} × ${canvas.height}")
                                }
                                painter.draw(canvas, visualTime, frame, true, sceneToDraw, zoomToDraw)
                            }
                            finally { surface.unlockCanvasAndPost(canvas) }
                        }
                    }
                    if (previousScene == null) onReady()
                    previousScene = sceneToDraw
                    previousZoom = zoomToDraw
                    previousPosition = position
                    previousPlaying = playing
                    delay(if (!frozen && (playing || painter.settling || idle)) 33L else 65L)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: RuntimeException) {
            android.util.Log.w("MusicSpace", "Could not render the surround surface", failure)
            failed()
        } finally {
            node?.removeAllComponents()
            node?.parent = null
        }
    }
}
