package com.tomdroid.auramediaplayer.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize3d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.GltfModel
import androidx.xr.scenecore.GltfModelEntity
import androidx.xr.scenecore.MovableComponent
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpatialEnvironment
import androidx.xr.scenecore.scene
import java.nio.file.Paths
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

internal enum class GardenStyle(val label: String, val case: String, val core: String, val details: String) {
    CRYSTALS("Crystal lantern", "lantern", "crystals", "fireflies"),
    LAVA("Lava lamp", "lava_case", "lava_blob", "lava_drop"),
    FERROFLUID("Ferrofluid", "ferro_case", "ferro_core", "ferro_rings"),
    PLASMA("Plasma globe", "plasma_case", "plasma_core", "plasma_arcs"),
}

internal data class Garden(val id: Int, val style: GardenStyle, val route: SpeakerRoute)

private class Planted(
    val style: GardenStyle,
    val housing: GltfModelEntity,
    val core: GltfModelEntity,
    val details: GltfModelEntity,
) {
    fun react(levels: Levels, time: Float, id: Int) {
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
        housing.removeAllComponents()
        housing.parent = null
    }
}

@Composable
internal fun TerrariumScene(
    session: Session, music: MusicViewModel, gardens: List<Garden>, placements: MutableMap<Int, Pose>,
    panelPose: Pose?, spatialSound: Boolean, canSpatialize: Boolean, onAudioStatus: (SpeakerStatus) -> Unit,
    ready: () -> Unit, onUnavailable: () -> Unit,
) {
    val current by rememberUpdatedState(gardens)
    val placementOrigin by rememberUpdatedState(panelPose)
    val onReady by rememberUpdatedState(ready)
    val failed by rememberUpdatedState(onUnavailable)
    val reportSound by rememberUpdatedState(onAudioStatus)
    val speakers = remember(session) { MutableStateFlow<List<TerrariumSpeaker>>(emptyList()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(session, music, lifecycle, spatialSound, canSpatialize) {
        when {
            !spatialSound -> reportSound(SpeakerStatus.OFF)
            !canSpatialize -> reportSound(SpeakerStatus.UNAVAILABLE)
            else -> lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                runTerrariumAudio(session, music, speakers, reportSound)
            }
        }
    }
    LaunchedEffect(session, music, lifecycle) {
        val models = mutableMapOf<String, GltfModel>()
        val planted = mutableMapOf<Int, Planted>()
        val environment = session.scene.spatialEnvironment
        val previous = environment.preferredPassthroughOpacity
        suspend fun model(name: String): GltfModel =
            models[name] ?: GltfModel.create(session, Paths.get("garden/$name.glb")).also { models[name] = it }

        try {
            environment.preferredPassthroughOpacity = 1f
            val motion = VisualMotion()
            var layoutOrigin: Pose? = null
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var time = 0f
                var notified = false
                var previousGardens = emptyList<Garden>()
                while (true) {
                    val requested = current
                    if (requested != previousGardens) {
                        val requestedById = requested.associateBy { it.id }
                        for ((id, garden) in planted.toMap()) {
                            val next = requestedById[id]
                            if (next?.style != garden.style) {
                                if (next != null) placements[id] = garden.housing.getPose(Space.ACTIVITY)
                                else placements.remove(id)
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
                            val origin = layoutOrigin ?: (placementOrigin
                                ?: session.scene.mainPanelEntity.getPose(Space.ACTIVITY)).also { layoutOrigin = it }
                            val occupied = planted.values.map { it.housing.getPose(Space.ACTIVITY).translation }
                            val position = placements[garden.id] ?: generateSequence(index) { it + 1 }
                                .map { slot ->
                                    val x = when (slot % 3) { 0 -> -.38f; 1 -> .38f; else -> 0f }
                                    origin.compose(Pose(Vector3(x, .10f + .44f * (slot / 3), .34f)))
                                }.first { candidate -> occupied.none { (candidate.translation - it).length < .35f } }
                            val housing = GltfModelEntity.create(session, shell, position, session.scene.activitySpace)
                            try {
                                val mover = MovableComponent.createSystemMovable(session, scaleInZ = false)
                                mover.size = FloatSize3d(.36f, .40f, .36f)
                                check(housing.addComponent(mover))
                                planted[garden.id] = Planted(style, housing, GltfModelEntity.create(session, core, parent = housing),
                                    GltfModelEntity.create(session, details, parent = housing))
                            } catch (error: Exception) {
                                housing.removeAllComponents()
                                housing.parent = null
                                throw error
                            }
                        }
                        speakers.value = requested.mapNotNull { garden ->
                            planted[garden.id]?.let { TerrariumSpeaker(it.housing, garden.route) }
                        }
                        previousGardens = requested
                    }
                    val playing = music.state.value.playing
                    val levels = motion.sample(music.audioFrame(), android.os.SystemClock.uptimeMillis()).levels
                    if (playing) time += .033f
                    for (garden in requested) planted[garden.id]?.react(levels, time, garden.id)
                    if (!notified) {
                        onReady()
                        notified = true
                    }
                    delay(if (playing || motion.hasEnergy) 33L else 120L)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            android.util.Log.w("MusicSpace", "Could not load terrarium", error)
            failed()
        } finally {
            speakers.value = emptyList()
            for ((id, garden) in planted) {
                runCatching {
                    placements[id] = garden.housing.getPose(Space.ACTIVITY)
                    garden.detach()
                }
            }
            models.values.toList().asReversed().forEach { runCatching { it.close() } }
            environment.preferredPassthroughOpacity =
                if (previous in 0f..1f) previous else SpatialEnvironment.NO_PASSTHROUGH_OPACITY_PREFERENCE
        }
    }
}
