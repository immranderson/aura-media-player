package com.tomdroid.auramediaplayer.music

import com.tomdroid.auramediaplayer.spatialaudio.SpeakerRoute
import androidx.lifecycle.ViewModel
import androidx.xr.runtime.math.Pose
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class ListeningState(
    val gardens: List<Garden> = listOf(Garden(1, GardenStyle.CRYSTALS, SpeakerRoute.MIX)),
    val nextId: Int = 2,
    val layouts: List<ListeningLayout> = emptyList(),
    val initialPoses: Map<Int, Pose> = emptyMap(),
    val layoutRevision: Int = 0,
    val scene: ListeningScene = ListeningScene.RESONANCE,
)

internal sealed interface ListeningIntent {
    data class ChooseScene(val scene: ListeningScene) : ListeningIntent
    data class SaveLayout(val name: String, val poses: Map<Int, Pose>) : ListeningIntent
    data class LoadLayout(val layout: ListeningLayout) : ListeningIntent
    data class DeleteLayout(val layout: ListeningLayout) : ListeningIntent
    data class Add(val style: GardenStyle, val route: SpeakerRoute = SpeakerRoute.OFF) : ListeningIntent
    data class Edit(val garden: Garden) : ListeningIntent
    data class Remove(val id: Int) : ListeningIntent
    data class SetRoutes(val routes: List<SpeakerRoute>) : ListeningIntent
}

internal fun reduceListening(state: ListeningState, intent: ListeningIntent): ListeningState = when (intent) {
    is ListeningIntent.ChooseScene -> state.copy(scene = intent.scene)
    is ListeningIntent.SaveLayout -> {
        val name = intent.name.trim()
        if (name.isBlank() || state.layouts.any { it.name.equals(name, ignoreCase = true) }) state
        else state.copy(layouts = state.layouts + ListeningLayout(name, state.gardens, intent.poses))
    }
    is ListeningIntent.LoadLayout -> state.copy(gardens = intent.layout.gardens, initialPoses = intent.layout.poses,
        nextId = (intent.layout.gardens.maxOfOrNull { it.id } ?: 0) + 1, layoutRevision = state.layoutRevision + 1)
    is ListeningIntent.DeleteLayout -> state.copy(layouts = state.layouts - intent.layout)
    is ListeningIntent.Add -> state.copy(
        gardens = state.gardens + Garden(state.nextId, intent.style, intent.route),
        nextId = state.nextId + 1,
    )
    is ListeningIntent.Edit -> state.copy(gardens = state.gardens.map {
        if (it.id == intent.garden.id) intent.garden else it
    })
    is ListeningIntent.Remove -> state.copy(gardens = state.gardens.filterNot { it.id == intent.id })
    is ListeningIntent.SetRoutes -> {
        val missing = (intent.routes.size - state.gardens.size).coerceAtLeast(0)
        val added = List(missing) { index ->
            Garden(state.nextId + index, GardenStyle.SPEAKER, SpeakerRoute.OFF)
        }
        state.copy(gardens = (state.gardens + added).mapIndexed { index, garden ->
            garden.copy(route = intent.routes.getOrElse(index) { SpeakerRoute.OFF })
        }, nextId = state.nextId + missing)
    }
}

@HiltViewModel
internal class ListeningSpaceViewModel @Inject constructor(private val repository: ListeningLayoutRepository) : ViewModel() {
    private val mutableState = MutableStateFlow(ListeningState(layouts = repository.load(), scene = repository.selectedScene()))
    val state = mutableState.asStateFlow()

    fun accept(intent: ListeningIntent) {
        val current = mutableState.value
        val next = reduceListening(current, intent)
        if (next.layouts != current.layouts) repository.save(next.layouts)
        if (next.scene != current.scene) repository.saveScene(next.scene)
        mutableState.value = next
    }
}
