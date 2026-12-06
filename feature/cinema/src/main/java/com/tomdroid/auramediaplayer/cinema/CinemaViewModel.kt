package com.tomdroid.auramediaplayer.cinema

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

@HiltViewModel
class CinemaViewModel @Inject internal constructor(
    private val movies: CinemaPreferences,
    private val presets: CinemaPresetRepository,
) : ViewModel() {
    private val messages = Channel<CinemaMessage>(Channel.UNLIMITED)
    private val transport = MutableSharedFlow<CinemaPlaybackEffect>()
    internal val playbackEffects = transport.asSharedFlow()
    private val mutableState = MutableStateFlow(CinemaState(presets.load(), movies.interaction()))
    internal val state = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            for (message in messages) {
                val current = mutableState.value
                if (message is CinemaMessage.Event.Opened) {
                    val movie = message.movie
                    if (current.movie != movie) {
                        val restored = movies.restore(movie?.uri, current.presets.defaultPreset)
                        mutableState.value = reduceCinema(current, CinemaMessage.Event.Restored(movie, restored))
                    }
                    continue
                }
                val next = reduceCinema(current, message)
                if (current == next) continue
                val uri = next.movie?.uri
                when (message) {
                    is CinemaMessage.Intent.EditPreset -> presets.save(next.presets)
                    is CinemaSetting -> movies.saveInteraction(next.interaction)
                    is CinemaMessage.Intent.SetAudio -> movies.saveAudioMode(uri, next.configuration.audio)
                    is CinemaMessage.Intent.SetDepth -> movies.saveGeneratedDepth(uri, next.configuration.generatedDepth)
                    is CinemaMessage.Intent.SetDepthStrength -> movies.saveDepthStrength(uri, next.configuration.depthStrength)
                    is CinemaMessage.Intent.ToggleToolbarDepth -> if (current.configuration.generatedDepth != next.configuration.generatedDepth) {
                        movies.saveGeneratedDepth(uri, next.configuration.generatedDepth)
                    }
                    is CinemaMessage.Intent.SelectDepthSynthesis -> movies.saveDepthSynthesis(uri, next.configuration.depthSynthesis)
                    is CinemaMessage.Intent.SelectDepthModel -> movies.saveDepthModel(uri, next.configuration.depthModel)
                    is CinemaMessage.Event.PlacementCommitted -> if (uri != null) {
                        movies.savePlacement(uri, checkNotNull(next.configuration.placement))
                    }
                    is CinemaMessage.Event.LayoutApplied -> if (uri != null) {
                        movies.saveLayout(uri, message.placement, next.configuration.audio, next.interaction.follow, message.depth)
                    }
                    else -> Unit
                }
                mutableState.value = next
                if (message is CinemaMessage.Intent.ToggleClearView) {
                    clearViewEffect(current, next)?.let { transport.emit(it) }
                }
            }
        }
    }

    internal fun accept(message: CinemaMessage) {
        messages.trySend(message)
    }
}
