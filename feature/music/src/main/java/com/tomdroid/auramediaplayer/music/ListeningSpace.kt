package com.tomdroid.auramediaplayer.music

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi
import androidx.xr.scenecore.GltfModel
import androidx.xr.scenecore.GltfModelEntity
import java.nio.file.Paths
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.InteractableComponent
import androidx.xr.scenecore.SurfaceEntity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.scene
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal class SpacePainter(private val context: Context) {
    private val shader = RuntimeShader(context.resources.openRawResource(R.raw.resonance).bufferedReader().use { it.readText() })
    private var campSkyReady = false

    private fun prepareCampSky() {
        if (campSkyReady) return
        val bitmap = BitmapFactory.decodeResource(context.resources, R.drawable.camp_sky,
            BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })
        val atlas = BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.CLAMP)
        atlas.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        shader.setInputBuffer("campSky", atlas)
        shader.setFloatUniform("campSkySize", bitmap.width.toFloat(), bitmap.height.toFloat())
        campSkyReady = true
    }

    init {
        shader.setInputShader("campSky", LinearGradient(0f, 0f, 1f, 1f, Color.BLACK, Color.BLACK, Shader.TileMode.CLAMP))
    }

    private val motion = VisualMotion()
    val settling get() = motion.hasEnergy
    private val paint = Paint().apply { shader = this@SpacePainter.shader }

    fun draw(canvas: Canvas, position: Long, frame: AudioFrame, surround: Boolean, scene: ListeningScene, zoom: Float = 1f, campGeometry: Boolean = false) {
        if (scene == ListeningScene.CAMP) prepareCampSky()
        shader.setFloatUniform("size", canvas.width.toFloat(), canvas.height.toFloat())
        shader.setFloatUniform("zoom", zoom)
        shader.setFloatUniform("sceneId", scene.shaderId)
        shader.setFloatUniform("campGeometry", if (campGeometry) 1f else 0f)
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
    viewerPose: () -> Pose?,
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
    val viewer by rememberUpdatedState(viewerPose)
    var root by remember(session) { mutableStateOf<Entity?>(null) }
    DisposableEffect(session) {
        val parent = runCatching { Entity.create(session, "Listening scene", parent = session.scene.activitySpace) }
            .onFailure { android.util.Log.w("MusicSpace", "Could not create the listening scene", it) }.getOrNull()
        root = parent
        if (parent == null) failed()
        onDispose {
            // Visibility and input must go away even if a canvas submission is still finishing.
            root = null
            runCatching { parent?.setEnabled(false) }
            runCatching { parent?.parent = null }
        }
    }
    LaunchedEffect(session, lifecycle, music, root) {
        val parent = root ?: return@LaunchedEffect
        var node: SurfaceEntity? = null
        var campModel: GltfModel? = null
        var camp: GltfModelEntity? = null
        var campAttempted = false
        try {
            val panelPose = session.scene.mainPanelEntity.getPose(Space.ACTIVITY)
            val sphere = SurfaceEntity.create(session, shape = listeningPanorama(),
                stereoMode = SurfaceEntity.StereoMode.MONO,
                pose = Pose(rotation = panelPose.rotation), parent = parent)
            node = sphere
            // Keep the sharper forward view while reducing the total number of shaded pixels.
            sphere.setSurfacePixelDimensions(IntSize2d(2560, 1280))
            val gesture = ListeningGesture()
            var pointer: InputEvent.Pointer? = null
            val interaction = InteractableComponent.create(session) {
                if (menuVisible) return@create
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
            }
            var interactive = false
            val surface = sphere.getSurface()
            val painter = SpacePainter(context)
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var previousPosition = -1L
                var previousPlaying: Boolean? = null
                var previousScene: ListeningScene? = null
                var previousZoom = 0f
                var visualTime = 0L
                var lastTick = SystemClock.uptimeMillis()
                while (true) {
                    val now = SystemClock.uptimeMillis()
                    val controls = menuVisible
                    if (controls && interactive) {
                        sphere.removeComponent(interaction)
                        interactive = false
                        pointer = null
                    } else if (!controls && !interactive) {
                        interactive = sphere.addComponent(interaction)
                    }
                    val position = music.position
                    val idle = music.state.value.currentId == null
                    val playing = music.state.value.playing
                    val sceneToDraw = selected
                    if (sceneToDraw == ListeningScene.CAMP && !campAttempted) {
                        campAttempted = true
                        try {
                            val model = GltfModel.create(session, Paths.get("garden/campsite.glb"))
                            campModel = model
                            val origin = viewer()?.translation ?: Pose.Identity.translation
                            camp = GltfModelEntity.create(session, model,
                                Pose(origin, panelPose.rotation), parent)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            android.util.Log.w("MusicSpace", "Campsite geometry could not open", failure)
                        }
                    }
                    if (sceneToDraw != previousScene) camp?.setEnabled(sceneToDraw == ListeningScene.CAMP)
                    val campVisible = sceneToDraw == ListeningScene.CAMP && camp != null
                    val zoomToDraw = magnification
                    val previewChanged = sceneToDraw != previousScene || zoomToDraw != previousZoom
                    if (playing || idle) visualTime += (now - lastTick).coerceAtMost(90L)
                    lastTick = now
                    val animating = playing || idle || painter.settling || position != previousPosition || playing != previousPlaying
                    if (previewChanged || animating) {
                        val frame = music.audioFrame(position)
                        withContext(Dispatchers.Default) {
                            val canvas = surface.lockHardwareCanvas()
                            try {
                                if (previousScene == null) {
                                    android.util.Log.d("MusicSpace", "Panorama buffer ${canvas.width} × ${canvas.height}")
                                }
                                painter.draw(canvas, visualTime, frame, true, sceneToDraw, zoomToDraw, campGeometry = campVisible)
                            }
                            finally { surface.unlockCanvasAndPost(canvas) }
                        }
                    }
                    if (previousScene != sceneToDraw) {
                        android.util.Log.d("MusicSpace", "Rendered ${sceneToDraw.title} in Full Space")
                    }
                    if (previousScene == null) onReady()
                    previousScene = sceneToDraw
                    previousZoom = zoomToDraw
                    previousPosition = position
                    previousPlaying = playing
                    val interval = if (controls || (!playing && !painter.settling && !idle)) 66L else 33L
                    delay((interval - (SystemClock.uptimeMillis() - now)).coerceAtLeast(1L))
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: RuntimeException) {
            android.util.Log.w("MusicSpace", "Could not render the surround surface", failure)
            failed()
        } finally {
            runCatching { camp?.parent = null }
            runCatching { campModel?.close() }
            runCatching { node?.removeAllComponents() }
            runCatching { node?.parent = null }
        }
    }
}
