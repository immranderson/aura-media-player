package com.tomdroid.auramediaplayer.music

import androidx.annotation.MainThread
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow

@HiltViewModel
internal class ListeningSpaceViewModel @Inject constructor(
    private val layouts: ListeningLayoutRepository,
    private val savedState: SavedStateHandle,
) : ViewModel() {
    private val mutableState = MutableStateFlow(ListeningState(
        layouts = layouts.load(),
        scene = layouts.selectedScene(),
        presentation = savedState["presentation"] ?: ListeningPresentation(),
        spatialSound = savedState["spatialSound"] ?: true,
    ))
    private val pendingEffects = Channel<ListeningEffect>(Channel.UNLIMITED)
    val state = mutableState.asStateFlow()
    val effects = pendingEffects.receiveAsFlow()

    fun restoreRoom() { layouts.activeRoom()?.let { accept(ListeningIntent.LoadLayout(it)) } }

    @MainThread
    fun accept(intent: ListeningIntent) {
        val current = mutableState.value
        val (next, effects) = reduceListening(current, intent)
        if (next.gardens != current.gardens || next.placements != current.placements) layouts.rememberArrangement(next)
        if (next.layouts != current.layouts) layouts.save(next.layouts)
        if (next.scene != current.scene) layouts.saveScene(next.scene)
        if (next.presentation != current.presentation) savedState["presentation"] = next.presentation
        if (next.spatialSound != current.spatialSound) savedState["spatialSound"] = next.spatialSound
        mutableState.value = next
        effects.forEach { pendingEffects.trySend(it) }
    }
}
