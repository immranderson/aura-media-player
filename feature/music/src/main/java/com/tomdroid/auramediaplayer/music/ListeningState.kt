package com.tomdroid.auramediaplayer.music

import androidx.xr.runtime.math.Pose
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerRoute
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerStatus
import java.io.Serializable

internal data class ListeningState(
    val gardens: List<Garden> = listOf(Garden(1, GardenStyle.CRYSTALS, SpeakerRoute.MIX)),
    val nextId: Int = 2,
    val layouts: List<ListeningLayout> = emptyList(),
    val placements: Map<Int, Pose> = emptyMap(),
    val layoutRevision: Int = 0,
    val scene: ListeningScene = ListeningScene.RESONANCE,
    val presentation: ListeningPresentation = ListeningPresentation(),
    val spatialSound: Boolean = true,
    val speakerStatus: SpeakerStatus = SpeakerStatus.OFF,
    val speakerTest: SpeakerTest? = null,
)

internal sealed interface ListeningIntent {
    data class ChooseScene(val scene: ListeningScene) : ListeningIntent
    data class SaveLayout(val name: String) : ListeningIntent
    data class LoadLayout(val layout: ListeningLayout) : ListeningIntent
    data class DeleteLayout(val layout: ListeningLayout) : ListeningIntent
    data class Add(val style: GardenStyle, val route: SpeakerRoute = SpeakerRoute.OFF) : ListeningIntent
    data class Edit(val garden: Garden) : ListeningIntent
    data class Remove(val id: Int) : ListeningIntent
    data class Place(val id: Int, val layoutRevision: Int, val pose: Pose) : ListeningIntent
    data class SetSpatialSound(val enabled: Boolean) : ListeningIntent
    data class AudioStatus(val status: SpeakerStatus) : ListeningIntent
    data class TestSpeaker(val id: Int) : ListeningIntent
    data class ShowListening(val space: ListeningCapabilities) : ListeningIntent
    data class Attach(val hasSongs: Boolean, val space: ListeningCapabilities) : ListeningIntent
    data class Back(val fullSpaceActive: Boolean) : ListeningIntent
    data object ShowPlaylists : ListeningIntent
    data object HideControls : ListeningIntent
    data object ToggleControls : ListeningIntent
    data object RevealControls : ListeningIntent
    data object LeaveSpace : ListeningIntent
    data object SpaceUnavailable : ListeningIntent
    data object OpenVideo : ListeningIntent
    data object OpenSharedTrack : ListeningIntent
    data object Detach : ListeningIntent
    data class Zoom(val value: Float) : ListeningIntent
    data class SetRoutes(val routes: List<SpeakerRoute>) : ListeningIntent
}

internal enum class MusicPage { LISTEN, PLAYLISTS }

internal data class ListeningPresentation(
    val page: MusicPage = MusicPage.PLAYLISTS,
    val attached: Boolean = false,
    val space: ListeningSpaceMode = ListeningSpaceMode.Window,
    val controlsVisible: Boolean = true,
    val zoom: Float = 1f,
) : Serializable {
    val fullSpace get() = space is ListeningSpaceMode.Immersive
    val spaceUnavailable get() = space == ListeningSpaceMode.Unavailable
}

internal sealed interface ListeningSpaceMode : Serializable {
    data object Window : ListeningSpaceMode
    data object Unavailable : ListeningSpaceMode
    data class Immersive(val returnToWindow: Boolean) : ListeningSpaceMode
}

internal data class SpeakerTest(val id: Int, val sequence: Int)
internal data class ListeningCapabilities(val hasSession: Boolean, val fullSpaceAvailable: Boolean, val spatialUi: Boolean)

internal enum class ListeningEffect { REQUEST_FULL_SPACE, REQUEST_HOME_SPACE, RECENTER_CONTROLS, OPEN_VIDEO }

internal data class ListeningUpdate(val state: ListeningState, val effects: List<ListeningEffect> = emptyList())

internal fun reduceListening(state: ListeningState, intent: ListeningIntent): ListeningUpdate {
    val panel = state.presentation
    fun showListening(space: ListeningCapabilities): ListeningUpdate {
        val mode = if (space.hasSession) {
            panel.space as? ListeningSpaceMode.Immersive ?: ListeningSpaceMode.Immersive(returnToWindow = !space.spatialUi)
        } else ListeningSpaceMode.Window
        val next = state.copy(presentation = panel.copy(page = MusicPage.LISTEN, space = mode, controlsVisible = true))
        return if (space.hasSession && !space.fullSpaceAvailable) {
            ListeningUpdate(next, listOf(ListeningEffect.REQUEST_FULL_SPACE))
        } else ListeningUpdate(next)
    }
    fun leaveSpace(returnHome: Boolean, openVideo: Boolean = false, failed: Boolean = false) = ListeningUpdate(
        state.copy(
            presentation = panel.copy(
                space = if (failed) ListeningSpaceMode.Unavailable else ListeningSpaceMode.Window,
                controlsVisible = true,
            ),
            speakerStatus = SpeakerStatus.OFF,
            speakerTest = null,
        ),
        buildList {
            if (returnHome) add(ListeningEffect.REQUEST_HOME_SPACE)
            if (openVideo) add(ListeningEffect.OPEN_VIDEO)
        },
    )
    fun reveal() = if (panel.fullSpace && !panel.controlsVisible) {
        ListeningUpdate(
            state.copy(presentation = panel.copy(controlsVisible = true)),
            listOf(ListeningEffect.RECENTER_CONTROLS),
        )
    } else ListeningUpdate(state)

    return when (intent) {
        is ListeningIntent.Attach -> {
            if (panel.attached) ListeningUpdate(state) else {
                val next = if (intent.hasSongs) showListening(intent.space) else ListeningUpdate(state)
                next.copy(state = next.state.copy(presentation = next.state.presentation.copy(attached = intent.space.hasSession)))
            }
        }
        is ListeningIntent.ShowListening -> showListening(intent.space)
        is ListeningIntent.Back -> when {
            intent.fullSpaceActive && !panel.controlsVisible -> reveal()
            panel.fullSpace -> leaveSpace(returnHome = true)
            else -> ListeningUpdate(state, listOf(ListeningEffect.OPEN_VIDEO))
        }
        ListeningIntent.RevealControls -> reveal()
        ListeningIntent.ToggleControls -> if (panel.fullSpace && panel.controlsVisible) {
            ListeningUpdate(state.copy(presentation = panel.copy(controlsVisible = false)))
        } else reveal()
        ListeningIntent.LeaveSpace -> leaveSpace(returnHome = true)
        ListeningIntent.SpaceUnavailable -> if (panel.fullSpace) {
            leaveSpace(returnHome = true, failed = true)
        } else ListeningUpdate(state)
        ListeningIntent.OpenVideo -> leaveSpace(
            (panel.space as? ListeningSpaceMode.Immersive)?.returnToWindow == true, openVideo = true,
        )
        else -> ListeningUpdate(updateListeningState(state, intent))
    }
}

private fun updateListeningState(state: ListeningState, intent: ListeningIntent): ListeningState = when (intent) {
    is ListeningIntent.ChooseScene -> state.copy(scene = intent.scene, presentation = state.presentation.copy(zoom = 1f))
    is ListeningIntent.SaveLayout -> {
        val name = intent.name.trim()
        if (name.isBlank() || state.layouts.any { it.name.equals(name, ignoreCase = true) }) state
        else state.copy(layouts = state.layouts + ListeningLayout(name, state.gardens, state.placements))
    }
    is ListeningIntent.LoadLayout -> state.copy(gardens = intent.layout.gardens, placements = intent.layout.poses,
        nextId = (intent.layout.gardens.maxOfOrNull { it.id } ?: 0) + 1, layoutRevision = state.layoutRevision + 1)
    is ListeningIntent.DeleteLayout -> state.copy(layouts = state.layouts - intent.layout)
    is ListeningIntent.Add -> state.copy(
        gardens = state.gardens + Garden(state.nextId, intent.style, intent.route),
        nextId = state.nextId + 1,
    )
    is ListeningIntent.Edit -> state.copy(gardens = state.gardens.map {
        if (it.id == intent.garden.id) intent.garden else it
    })
    is ListeningIntent.Remove -> state.copy(
        gardens = state.gardens.filterNot { it.id == intent.id },
        placements = state.placements - intent.id,
    )
    is ListeningIntent.Place -> if (intent.layoutRevision == state.layoutRevision && state.gardens.any { it.id == intent.id }) {
        state.copy(placements = state.placements + (intent.id to intent.pose))
    } else state
    is ListeningIntent.SetSpatialSound -> state.copy(spatialSound = intent.enabled)
    is ListeningIntent.AudioStatus -> state.copy(speakerStatus = intent.status)
    is ListeningIntent.TestSpeaker -> state.copy(speakerTest = SpeakerTest(intent.id, (state.speakerTest?.sequence ?: 0) + 1))
    ListeningIntent.ShowPlaylists -> state.copy(presentation = state.presentation.copy(page = MusicPage.PLAYLISTS))
    ListeningIntent.OpenSharedTrack -> state.copy(presentation = state.presentation.copy(page = MusicPage.LISTEN, attached = true))
    ListeningIntent.HideControls -> if (state.presentation.fullSpace) {
        state.copy(presentation = state.presentation.copy(controlsVisible = false))
    } else state
    ListeningIntent.Detach -> state.copy(
        presentation = ListeningPresentation(), spatialSound = true, speakerStatus = SpeakerStatus.OFF, speakerTest = null,
    )
    is ListeningIntent.Zoom -> state.copy(presentation = state.presentation.copy(zoom = intent.value.coerceIn(.45f, 3f)))
    is ListeningIntent.SetRoutes -> {
        val missing = (intent.routes.size - state.gardens.size).coerceAtLeast(0)
        val added = List(missing) { index ->
            Garden(state.nextId + index, GardenStyle.SPEAKER, SpeakerRoute.OFF)
        }
        state.copy(gardens = (state.gardens + added).mapIndexed { index, garden ->
            garden.copy(route = intent.routes.getOrElse(index) { SpeakerRoute.OFF })
        }, nextId = state.nextId + missing, spatialSound = true)
    }
    is ListeningIntent.Attach, is ListeningIntent.ShowListening, is ListeningIntent.Back,
    ListeningIntent.RevealControls, ListeningIntent.ToggleControls, ListeningIntent.LeaveSpace, ListeningIntent.SpaceUnavailable,
    ListeningIntent.OpenVideo -> state
}
