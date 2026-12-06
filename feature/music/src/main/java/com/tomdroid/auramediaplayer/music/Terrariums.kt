package com.tomdroid.auramediaplayer.music

import android.os.SystemClock
import android.util.Log

import com.tomdroid.auramediaplayer.spatialaudio.SpeakerRoute
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerStatus
import com.tomdroid.auramediaplayer.spatialaudio.TerrariumSpeaker
import com.tomdroid.auramediaplayer.spatialaudio.runSpatialAudio
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.GltfModel
import androidx.xr.scenecore.GltfModelEntity
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.Entity
import com.tomdroid.auramediaplayer.spatial.PointerCapture
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpatialEnvironment
import androidx.xr.scenecore.scene
import java.nio.file.Paths
import kotlin.math.cos
import kotlin.math.sin
import com.tomdroid.auramediaplayer.spatialaudio.playSpeakerTest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

internal enum class GardenStyle(val label: String, val case: String, val core: String, val details: String) {
    CRYSTALS("Crystal lantern", "lantern", "crystals", "fireflies"),
    LAVA("Lava lamp", "lava_case", "lava_blob", "lava_drop"),
    FERROFLUID("Ferrofluid", "ferro_case", "ferro_core", "ferro_rings"),
    PLASMA("Plasma globe", "plasma_case", "plasma_core", "plasma_arcs"),
    GALAXY("Galaxy cube", "galaxy_shell", "glass_core", "galaxy_stars"),
    NEBULA("Nebula globe", "nebula_shell", "glass_core", "nebula_stars"),
    SPEAKER("Bookshelf speaker", "speaker_case", "speaker_woofer", "speaker_tweeter"),
    SUBWOOFER("Subwoofer", "sub_case", "sub_woofer", "sub_cap");

    val isSpeaker get() = this == SPEAKER || this == SUBWOOFER
    val hasVolume get() = this == GALAXY || this == NEBULA
}

internal enum class SpeakerDispersion(val label: String, private val rearTreble: Float) {
    WIDE("Wide", .55f), FOCUSED("Focused", .15f);

    fun trebleGain(facing: Float): Float {
        val onAxis = facing.coerceIn(0f, 1f)
        return rearTreble + (1f - rearTreble) * onAxis * onAxis
    }
}

internal data class Garden(
    val id: Int,
    val style: GardenStyle,
    val route: SpeakerRoute,
    val dispersion: SpeakerDispersion = SpeakerDispersion.WIDE,
)

private class Planted(
    val style: GardenStyle,
    val housing: GltfModelEntity,
    val core: GltfModelEntity,
    val details: GltfModelEntity,
    val input: TerrariumInput,
    var volume: TerrariumVolume?,
) {
    suspend fun react(levels: Levels, time: Float, id: Int, eyes: VolumeEyes?) {
        val phase = time + id * 1.07f
        when (style) {
            GardenStyle.CRYSTALS -> {
                val growth = .25f * levels.bass + .10f * levels.mid
                core.setScale(1f + growth)
                core.setPose(Pose(Vector3(0f, .089f * growth, 0f)))
                details.setPose(Pose(Vector3(0f, .023f * levels.high, 0f), turn(phase * 18f)))
                details.setScale(1f + .20f * levels.onset)
            }
            GardenStyle.LAVA -> {
                core.setPose(Pose(Vector3(.019f * sin(phase), .067f * sin(phase * .66f), 0f), turn(phase * 20f)))
                core.setScale(.89f + .28f * levels.bass)
                details.setPose(Pose(Vector3(.038f * cos(phase), -.077f * sin(phase * .66f + .46f),
                    .041f * sin(phase)), turn(-phase * 17f)))
                details.setScale(.77f + .28f * levels.mid)
            }
            GardenStyle.FERROFLUID -> {
                core.setPose(Pose(Vector3(0f, .003f + .027f * levels.bass, 0f),
                    turn(phase * 28f) * Quaternion.fromAxisAngle(Vector3.Right, 17f * sin(phase))))
                core.setScale(.88f + .26f * levels.bass + .12f * levels.mid)
                details.setPose(Pose(rotation = turn(-phase * 12f)))
                details.setScale(.96f + .10f * levels.high)
            }
            GardenStyle.GALAXY, GardenStyle.NEBULA -> {
                core.setScale(.72f + .52f * levels.bass)
                val tilt = if (style == GardenStyle.GALAXY) Quaternion.fromAxisAngle(Vector3.Right, -20f)
                    else Quaternion.Identity
                details.setPose(Pose(rotation = turn(phase * 2.6f) * tilt))
                if (eyes != null) {
                    try {
                        volume?.draw(eyes, levels, phase)
                    } catch (failure: RuntimeException) {
                        if (failure is CancellationException) throw failure
                        Log.w("TerrariumVolume", "Volume rendering failed. Keeping the spatial particles.", failure)
                        volume?.close()
                        volume = null
                    }
                }
            }
            GardenStyle.SPEAKER, GardenStyle.SUBWOOFER -> {
                core.setScale(1f + .035f * levels.bass)
            }
            GardenStyle.PLASMA -> {
                core.setScale(.90f + .51f * levels.bass)
                details.setPose(Pose(rotation = turn(phase * 22f) *
                    Quaternion.fromAxisAngle(Vector3.Right, 13f * sin(phase * .7f))))
                details.setScale(.82f + .12f * levels.high + .07f * levels.onset)
            }
        }
    }

    private fun turn(degrees: Float) = Quaternion.fromAxisAngle(Vector3.Up, degrees % 360f)

    fun detach() {
        volume?.close()
        input.close()
        housing.removeAllComponents()
        housing.parent = null
    }
}

@Composable
internal fun TerrariumScene(
    session: Session, music: MusicViewModel, gardens: List<Garden>, placements: Map<Int, Pose>, layoutRevision: Int,
    panelPose: Pose?, listenerPose: () -> Pose?, spatialSound: Boolean, canSpatialize: Boolean,
    testRequest: SpeakerTest?, onPlacement: (Int, Pose) -> Unit, onAudioStatus: (SpeakerStatus) -> Unit,
    onTap: () -> Unit, ready: () -> Unit, onUnavailable: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val current by rememberUpdatedState(gardens)
    val savedPlacements by rememberUpdatedState(placements)
    val placementOrigin by rememberUpdatedState(panelPose)
    val listener by rememberUpdatedState(listenerPose)
    val test by rememberUpdatedState(testRequest)
    val onReady by rememberUpdatedState(ready)
    val recallOnTap by rememberUpdatedState(onTap)
    val failed by rememberUpdatedState(onUnavailable)
    val reportSound by rememberUpdatedState(onAudioStatus)
    val speakers = remember(session) { MutableStateFlow<List<TerrariumSpeaker>>(emptyList()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(session, music, lifecycle, spatialSound, canSpatialize) {
        when {
            !spatialSound -> reportSound(SpeakerStatus.OFF)
            !canSpatialize -> reportSound(SpeakerStatus.UNAVAILABLE)
            else -> lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                runSpatialAudio(session, music.spectrum.spatialInput, music.spectrum.decoderEpoch,
                    { SpeakerClock(music.position, music.state.value.playing, music.state.value.seekRevision) },
                    music::usePointSources, speakers, reportSound)
            }
        }
    }
    LaunchedEffect(session, music, lifecycle, layoutRevision) {
        val models = mutableMapOf<String, GltfModel>()
        val planted = mutableMapOf<Int, Planted>()
        val capture = PointerCapture<InputEvent.Pointer, Entity>()
        val environment = session.scene.spatialEnvironment
        val previous = environment.preferredPassthroughOpacity
        suspend fun model(name: String): GltfModel =
            models[name] ?: GltfModel.create(session, Paths.get("garden/$name.glb")).also { models[name] = it }

        var layoutOrigin: Pose? = null
        var tested = test?.sequence
        val viewpoints by lazy { TerrariumViewpoints(session) }
        try {
            environment.preferredPassthroughOpacity = 1f
            val motion = VisualMotion()
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var time = 0f
                var lastTick = SystemClock.uptimeMillis()
                var notified = false
                var previousGardens = emptyList<Garden>()
                while (true) {
                    val now = SystemClock.uptimeMillis()
                    val requested = current
                    if (requested != previousGardens) {
                        val requestedById = requested.associateBy { it.id }
                        for ((id, garden) in planted.toMap()) {
                            val next = requestedById[id]
                            if (next?.style != garden.style) {
                                planted.remove(id)
                                garden.detach()
                            }
                        }
                        for ((index, garden) in requested.withIndex()) {
                            if (garden.id in planted) continue
                            val style = garden.style
                            val shell = model(style.case)
                            val core = model(style.core)
                            val details = model(style.details)
                            val origin = layoutOrigin ?: run {
                                val fallback = placementOrigin ?: session.scene.mainPanelEntity.getPose(Space.ACTIVITY)
                                val rooms = com.tomdroid.auramediaplayer.spatial.SavedRooms(context)
                                rooms.active?.let { name ->
                                    val pose = rooms.locate(session, name, fallback)
                                    rooms.room(name)?.optJSONArray("gardenOffset")?.let {
                                        pose compose com.tomdroid.auramediaplayer.spatial.SavedRooms.decode(it)
                                    } ?: pose
                                } ?: fallback
                            }.also { layoutOrigin = it; com.tomdroid.auramediaplayer.spatial.SavedRooms.gardenOrigins[session] = it }
                            val occupied = planted.values.map { it.housing.getPose(Space.ACTIVITY).translation }
                            val position = savedPlacements[garden.id]?.let(origin::compose) ?: generateSequence(index) { it + 1 }
                                .map { slot ->
                                    val x = when (slot % 3) { 0 -> -.38f; 1 -> .38f; else -> 0f }
                                    origin.compose(Pose(Vector3(x, .10f + .44f * (slot / 3), .34f)))
                                }.first { candidate -> occupied.none { (candidate.translation - it).length < .35f } }
                            val housing = GltfModelEntity.create(session, shell, position, session.scene.activitySpace)
                            try {
                                planted[garden.id] = Planted(style, housing, GltfModelEntity.create(session, core, parent = housing),
                                    GltfModelEntity.create(session, details, parent = housing), TerrariumInput(
                                        session, housing,
                                        GltfModelEntity.create(session, model("selection_outline"), parent = housing)
                                            .also { it.setEnabled(false) }, capture,
                                        if (style == GardenStyle.SPEAKER) Vector3(.125f, .19f, .135f)
                                        else Vector3(.18f, .20f, .18f),
                                        round = style == GardenStyle.NEBULA || style == GardenStyle.PLASMA,
                                        onTap = { recallOnTap() },
                                    ) { pose ->
                                        onPlacement(garden.id, origin.inverse compose pose)
                                    }, if (style.hasVolume) {
                                        runCatching { TerrariumVolume(context, session, housing, style == GardenStyle.NEBULA) }
                                            .onFailure { Log.w("TerrariumVolume", "Could not create the volume surface", it) }
                                            .getOrNull()
                                    } else null)
                                if (garden.id !in savedPlacements) onPlacement(garden.id, origin.inverse compose position)
                            } catch (error: Exception) {
                                housing.removeAllComponents()
                                housing.parent = null
                                throw error
                            }
                        }
                        previousGardens = requested
                    }
                    val head = listener() ?: layoutOrigin?.compose(Pose(Vector3(0f, 0f, 1.45f)))
                    val ear = head?.translation
                    speakers.value = requested.mapNotNull { garden ->
                        val plantedObject = planted[garden.id] ?: return@mapNotNull null
                        val directional = garden.style == GardenStyle.SPEAKER
                        val facing = if (directional && ear != null) {
                            val pose = plantedObject.housing.getPose(Space.ACTIVITY)
                            val local = pose.inverse.transformPoint(ear)
                            if (local.length > .01f) local.z / local.length else 1f
                        } else 1f
                        TerrariumSpeaker(plantedObject.housing, garden.route,
                            gain = .74f + .26f * facing.coerceIn(0f, 1f),
                            trebleGain = garden.dispersion.trebleGain(facing).takeIf { directional },
                        )
                    }
                    test?.let { (id, revision) ->
                        if (revision != tested && canSpatialize) {
                            tested = revision
                            planted[id]?.let { objectToTest ->
                                launch {
                                    try { playSpeakerTest(session, objectToTest.housing, objectToTest.style == GardenStyle.SUBWOOFER) }
                                    catch (cancelled: CancellationException) { throw cancelled }
                                    catch (error: RuntimeException) {
                                        android.util.Log.w("MusicSpace", "Speaker test failed", error)
                                        reportSound(SpeakerStatus.UNAVAILABLE)
                                    }
                                }
                            }
                        }
                    }
                    val playing = music.state.value.playing
                    val levels = motion.sample(music.audioFrame(), now).levels
                    if (playing) time += (now - lastTick).coerceAtMost(66L) / 1000f * music.state.value.intensity.speed
                    lastTick = now
                    val hasVolumes = planted.values.any { it.volume != null }
                    val eyes = if (hasVolumes) head?.let(viewpoints::eyes) else null
                    for (garden in requested) planted[garden.id]?.react(levels, time, garden.id, eyes)
                    if (!notified) {
                        onReady()
                        notified = true
                    }
                    val interval = if (playing || motion.hasEnergy || hasVolumes) 33L else 120L
                    delay((interval - (SystemClock.uptimeMillis() - now)).coerceAtLeast(1L))
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            android.util.Log.w("MusicSpace", "Could not load terrarium", error)
            failed()
        } finally {
            speakers.value = emptyList()
            for (garden in planted.values) runCatching { garden.detach() }
            models.values.toList().asReversed().forEach { runCatching { it.close() } }
            environment.preferredPassthroughOpacity =
                if (previous in 0f..1f) previous else SpatialEnvironment.NO_PASSTHROUGH_OPACITY_PREFERENCE
        }
    }
}
