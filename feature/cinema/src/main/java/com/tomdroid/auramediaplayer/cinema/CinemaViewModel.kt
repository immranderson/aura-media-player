package com.tomdroid.auramediaplayer.cinema

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class CinemaMovie(val uri: String, val opening: Int)
internal data class CinemaPlacement(
    val shape: CinemaShape,
    val seat: CinemaSeat,
    val profile: TheaterProfile? = null,
)

internal enum class DepthSynthesis { SMOOTH, EDGE_AWARE }

internal data class CinemaConfiguration(
    val placement: CinemaPlacement? = null,
    val audio: CinemaAudioMode = CinemaAudioMode.DEVICE,
    val generatedDepth: Boolean = false,
    val depthSynthesis: DepthSynthesis = DepthSynthesis.SMOOTH,
)

internal data class CinemaInteraction(
    val pinchOnly: Boolean = false,
    val follow: Boolean = false,
    val palmEnabled: Boolean = false,
    val holdMillis: Int = 1000,
    val depthStrength: Float = .6f,
)

internal sealed interface CinemaSetting : CinemaMessage.Intent {
    data class OverlayOnPinch(val enabled: Boolean) : CinemaSetting
    data class Follow(val enabled: Boolean) : CinemaSetting
    data class PalmShortcut(val enabled: Boolean) : CinemaSetting
    data class PalmHold(val millis: Int) : CinemaSetting
    data class DepthStrength(val strength: Float) : CinemaSetting
}

internal sealed interface CinemaPanel {
    data object Toolbar : CinemaPanel
    data object Options : CinemaPanel
    data object Preferences : CinemaPanel
    data object Recents : CinemaPanel
    data class Tracks(val type: Int) : CinemaPanel
}

internal data class CinemaState(
    val presets: CinemaPresetState,
    val interaction: CinemaInteraction = CinemaInteraction(),
    val movie: CinemaMovie? = null,
    val configuration: CinemaConfiguration = CinemaConfiguration(),
    val panel: CinemaPanel = CinemaPanel.Toolbar,
    val awaitingCenter: Boolean = false,
    val compareIn2d: Boolean = false,
    val audioStatus: SpeakerStatus = SpeakerStatus.OFF,
)

internal sealed interface CinemaMessage {
    sealed interface Intent : CinemaMessage {
        data class ShowPanel(val panel: CinemaPanel) : Intent
        data class SetAudio(val movie: CinemaMovie, val mode: CinemaAudioMode) : Intent
        data class SetDepth(val movie: CinemaMovie, val enabled: Boolean) : Intent
        data class ToggleDepthComparison(val movie: CinemaMovie) : Intent
        data class SelectDepthSynthesis(val movie: CinemaMovie, val synthesis: DepthSynthesis) : Intent
        data object BeginCenter : Intent
        data object CancelCenter : Intent
        data class EditPreset(val edit: CinemaPresetIntent) : Intent
    }

    sealed interface Event : CinemaMessage {
        data class Opened(val movie: CinemaMovie?) : Event
        data class Restored(val movie: CinemaMovie?, val configuration: CinemaConfiguration) : Event
        data class PlacementCommitted(val movie: CinemaMovie, val placement: CinemaPlacement) : Event
        data class AudioChanged(val movie: CinemaMovie, val mode: CinemaAudioMode, val status: SpeakerStatus) : Event
        data class LayoutApplied(val movie: CinemaMovie, val placement: CinemaPlacement, val audio: CinemaAudioMode?) : Event
        data object OverlayDismissed : Event
        data object CenterConfirmed : Event
    }
}

internal fun reduceCinema(state: CinemaState, message: CinemaMessage): CinemaState = when (message) {
    is CinemaMessage.Intent.ShowPanel -> state.copy(panel = message.panel)
    is CinemaSetting -> state.copy(interaction = with(state.interaction) {
        when (message) {
            is CinemaSetting.OverlayOnPinch -> copy(pinchOnly = message.enabled)
            is CinemaSetting.Follow -> copy(follow = message.enabled)
            is CinemaSetting.PalmShortcut -> copy(palmEnabled = message.enabled)
            is CinemaSetting.PalmHold -> copy(holdMillis = message.millis.coerceIn(500, 3000))
            is CinemaSetting.DepthStrength -> copy(depthStrength = message.strength.coerceIn(.1f, 1f))
        }
    })
    is CinemaMessage.Intent.SetAudio -> if (state.movie == message.movie && state.configuration.audio != message.mode) {
        state.copy(configuration = state.configuration.copy(audio = message.mode), audioStatus = SpeakerStatus.OFF)
    } else state
    is CinemaMessage.Intent.SetDepth -> if (state.movie == message.movie) {
        state.copy(configuration = state.configuration.copy(generatedDepth = message.enabled), compareIn2d = false)
    } else state
    is CinemaMessage.Intent.SelectDepthSynthesis -> if (state.movie == message.movie) {
        state.copy(configuration = state.configuration.copy(depthSynthesis = message.synthesis))
    } else state
    is CinemaMessage.Intent.ToggleDepthComparison -> if (state.movie == message.movie && state.configuration.generatedDepth) {
        state.copy(compareIn2d = !state.compareIn2d)
    } else state
    CinemaMessage.Intent.BeginCenter -> state.copy(awaitingCenter = state.movie != null)
    CinemaMessage.Intent.CancelCenter, CinemaMessage.Event.CenterConfirmed -> state.copy(awaitingCenter = false)
    is CinemaMessage.Intent.EditPreset -> state.copy(presets = reducePresets(state.presets, message.edit))
    is CinemaMessage.Event.Opened -> state
    is CinemaMessage.Event.Restored -> state.copy(
        movie = message.movie,
        configuration = message.configuration,
        panel = CinemaPanel.Toolbar,
        awaitingCenter = false,
        compareIn2d = false,
        audioStatus = SpeakerStatus.OFF,
    )
    is CinemaMessage.Event.PlacementCommitted -> if (state.movie == message.movie) {
        val placement = message.placement.copy(profile = state.configuration.placement?.profile ?: message.placement.profile)
        state.copy(configuration = state.configuration.copy(placement = placement))
    } else state
    is CinemaMessage.Event.LayoutApplied -> if (state.movie == message.movie) {
        val audio = message.audio ?: state.configuration.audio
        state.copy(
            configuration = state.configuration.copy(placement = message.placement, audio = audio),
            audioStatus = if (audio == state.configuration.audio) state.audioStatus else SpeakerStatus.OFF,
            interaction = state.interaction.copy(follow = false),
        )
    } else state
    is CinemaMessage.Event.AudioChanged -> if (state.movie == message.movie && state.configuration.audio == message.mode) {
        state.copy(audioStatus = message.status)
    } else state
    CinemaMessage.Event.OverlayDismissed -> state.copy(panel = CinemaPanel.Toolbar)
}

@HiltViewModel
class CinemaViewModel @Inject internal constructor(
    private val movies: CinemaPreferences,
    private val presets: CinemaPresetRepository,
) : ViewModel() {
    private val messages = Channel<CinemaMessage>(Channel.UNLIMITED)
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
                    is CinemaMessage.Intent.SelectDepthSynthesis -> movies.saveDepthSynthesis(uri, next.configuration.depthSynthesis)
                    is CinemaMessage.Event.PlacementCommitted -> if (uri != null) {
                        movies.savePlacement(uri, checkNotNull(next.configuration.placement))
                    }
                    is CinemaMessage.Event.LayoutApplied -> if (uri != null) {
                        movies.saveLayout(uri, message.placement, next.configuration.audio, next.interaction.follow)
                    }
                    else -> Unit
                }
                mutableState.value = next
            }
        }
    }

    internal fun accept(message: CinemaMessage) {
        messages.trySend(message)
    }
}
