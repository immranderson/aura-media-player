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
import android.view.Surface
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
import androidx.compose.ui.platform.LocalView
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class SpacePainter(private val context: Context) {
    private fun shader(resource: Int) = RuntimeShader(context.resources.openRawResource(resource).bufferedReader().use { it.readText() })
    private val shader by lazy { shader(R.raw.panorama) }
    private val rhythmPainter = RhythmPainter()
    private val tunnelShader by lazy { shader(R.raw.tunnel) }
    private val wavePixels = IntArray(AudioWave.SAMPLE_COUNT)
    private val waveBitmap by lazy { Bitmap.createBitmap(wavePixels.size, 1, Bitmap.Config.ARGB_8888) }
    private val resonance = ResonancePainter()
    private var campSkyReady = false
    private var skyPrepared = false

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


    private val motion = VisualMotion()
    val settling get() = motion.hasEnergy
    private val paint = Paint()
    private val frontTimes = FloatArray(WAVE_FRONT_LIMIT)
    private val frontStrengths = FloatArray(WAVE_FRONT_LIMIT)
    private var previousTime = Long.MIN_VALUE

    fun draw(canvas: Canvas, visualTime: Long, frame: AudioFrame, surround: Boolean, scene: ListeningScene,
             zoom: Float = 1f, campGeometry: Boolean = false, rhythm: RhythmFrame = RhythmFrame.Quiet) {
        val now = SystemClock.uptimeMillis()
        val elapsed = if (previousTime == Long.MIN_VALUE) 33L else (now - previousTime).coerceIn(0L, 100L)
        previousTime = now
        val signal = motion.sample(frame, now)
        if (scene == ListeningScene.RESONANCE) {
            resonance.draw(canvas, signal, surround, zoom, visualTime / 1000f, rhythm)
            return
        }
        val time = visualTime / 1000f
        val style = scene.rhythm
        if (style != null) {
            rhythmPainter.draw(canvas, style, rhythm, signal, time, elapsed.toFloat(), surround, zoom)
            return
        }
        if (scene == ListeningScene.HELIX || scene == ListeningScene.PRISM || scene == ListeningScene.KALEIDOSCOPE) {
            val tunnel = tunnelShader
            tunnel.setFloatUniform("size", canvas.width.toFloat(), canvas.height.toFloat())
            tunnel.setFloatUniform("time", time)
            tunnel.setFloatUniform("zoom", zoom)
            tunnel.setFloatUniform("surround", if (surround) 1f else 0f)
            tunnel.setFloatUniform("prism", if (scene == ListeningScene.PRISM) 1f else 0f)
            rhythm.wave.copyTexturePixels(wavePixels)
            waveBitmap.setPixels(wavePixels, 0, wavePixels.size, 0, 0, wavePixels.size, 1)
            tunnel.setInputBuffer("waveform", BitmapShader(waveBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
            })
            tunnel.setFloatUniform("waveOrigin", rhythm.wave.textureOrigin())
            tunnel.setFloatUniform("waveSamplesPerMeter", 1000f / (AudioWave.STEP_MS * 8.7f))
            paint.shader = tunnel
            canvas.drawRect(0f, 0f, canvas.width.toFloat(), canvas.height.toFloat(), paint)
            return
        }
        val active = shader
        if (!skyPrepared) {
            active.setInputShader("campSky", LinearGradient(0f, 0f, 1f, 1f, Color.BLACK, Color.BLACK, Shader.TileMode.CLAMP))
            skyPrepared = true
        }
        if (scene == ListeningScene.CAMP) prepareCampSky()
        val bands = signal.levels
        active.setFloatUniform("size", canvas.width.toFloat(), canvas.height.toFloat())
        active.setFloatUniform("time", time)
        active.setFloatUniform("surround", if (surround) 1f else 0f)
        active.setFloatUniform("sceneId", scene.shaderId)
        active.setFloatUniform("campGeometry", if (campGeometry) 1f else 0f)
        active.setFloatUniform("audio", bands.bass, bands.mid, bands.high, signal.amplitude.height)
        setFronts(active, rhythm)
        paint.shader = active
        canvas.drawRect(0f, 0f, canvas.width.toFloat(), canvas.height.toFloat(), paint)
    }

    private fun setFronts(shader: RuntimeShader, rhythm: RhythmFrame) {
        frontTimes.fill(0f)
        frontStrengths.fill(0f)
        for ((index, cue) in rhythm.fronts.withIndex()) {
            val seconds = cue.offsetMs / 1000f
            frontTimes[index] = seconds
            frontStrengths[index] = cue.strength * .44f + rhythm.wave.height(seconds) * .56f
        }
        shader.setFloatUniform("frontTimes", frontTimes)
        shader.setFloatUniform("frontStrengths", frontStrengths)
    }
}

@Composable
internal fun SpacePreview(music: MusicViewModel, scene: ListeningScene, modifier: Modifier) {
    val state by music.state.collectAsStateWithLifecycle()
    val selected by rememberUpdatedState(scene)
    AndroidView(modifier = modifier, factory = { context ->
        object : View(context) {
            private val painter = SpacePainter(context)
            private val clock = VisualClock()
            override fun onDraw(canvas: Canvas) {
                val position = music.position
                val playing = music.state.value.playing
                val scene = selected
                val time = clock.advance(SystemClock.uptimeMillis(), playing)
                val rhythm = music.rhythmAt(position, scene.rhythm ?: RhythmStyle.COMET)
                painter.draw(canvas, time, music.audioFrame(position), false, scene, rhythm = rhythm)
                if ((playing || painter.settling) && isShown) postInvalidateOnAnimation()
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
    val displayRate = LocalView.current.display?.refreshRate?.coerceAtLeast(60f) ?: 60f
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
    LaunchedEffect(session, lifecycle, music, root, displayRate) {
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
            sphere.setSurfacePixelDimensions(IntSize2d(3072, 1536))
            val gesture = ListeningGesture()
            var pointer: InputEvent.Pointer? = null
            val interaction = InteractableComponent.create(session) {
                if (menuVisible) return@create
                val ray = it.direction - it.origin
                when (it.action) {
                    InputEvent.Action.DOWN -> if (pointer == null) {
                        pointer = it.pointerType
                        gesture.start(it.origin, ray, magnification, fromHand = it.source == InputEvent.Source.HANDS)
                    }
                    InputEvent.Action.MOVE -> if (pointer == it.pointerType) setZoom(gesture.move(it.origin, ray))
                    InputEvent.Action.UP -> if (pointer == it.pointerType) {
                        pointer = null
                        if (gesture.isTap) reveal()
                    }
                    InputEvent.Action.CANCEL -> if (pointer == it.pointerType) pointer = null
                }
            }
            var interactive = false
            val surface = sphere.getSurface()
            runCatching { surface.setFrameRate(displayRate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT) }
            val painter = SpacePainter(context)
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                coroutineScope {
                    val presentation = MutableStateFlow(SurroundPresentation(
                        selected, magnification, menuVisible, false, music.visualAudio()))
                    launch { renderSurround(surface, painter, presentation, onReady) }
                    var previousScene: ListeningScene? = null
                    while (true) {
                        val controls = menuVisible
                        if (controls && interactive) {
                            sphere.removeComponent(interaction)
                            interactive = false
                            pointer = null
                        } else if (!controls && !interactive) {
                            interactive = sphere.addComponent(interaction)
                        }
                        val scene = selected
                        if (scene == ListeningScene.CAMP && !campAttempted) {
                            campAttempted = true
                            try {
                                val model = GltfModel.create(session, Paths.get("garden/campsite.glb"))
                                campModel = model
                                val origin = viewer()?.translation ?: Pose.Identity.translation
                                camp = GltfModelEntity.create(session, model, Pose(origin, panelPose.rotation), parent)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                android.util.Log.w("MusicSpace", "Campsite geometry could not open", failure)
                            }
                        }
                        if (scene != previousScene) camp?.setEnabled(scene == ListeningScene.CAMP)
                        presentation.value = SurroundPresentation(
                            scene, magnification, controls, scene == ListeningScene.CAMP && camp != null, music.visualAudio())
                        previousScene = scene
                        delay(28L)
                    }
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
