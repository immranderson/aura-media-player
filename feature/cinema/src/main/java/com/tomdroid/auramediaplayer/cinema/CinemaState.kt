package com.tomdroid.auramediaplayer.cinema

import com.tomdroid.auramediaplayer.spatialaudio.SpeakerStatus

internal data class CinemaMovie(val uri: String, val opening: Int)
internal data class CinemaPlacement(
    val shape: CinemaShape,
    val seat: CinemaSeat,
    val profile: TheaterProfile? = null,
)

internal enum class DepthSynthesis { SMOOTH, EDGE_AWARE }
internal enum class DepthModel { ZIP_DEPTH, ZIP_DEPTH_FAST, MIDAS }

internal const val DEFAULT_DEPTH_STRENGTH = .35f

internal data class CinemaPresetDepth(
    val enabled: Boolean,
    val strength: Float,
    val synthesis: DepthSynthesis,
    val model: DepthModel = DepthModel.ZIP_DEPTH,
)

internal data class CinemaConfiguration(
    val placement: CinemaPlacement? = null,
    val audio: CinemaAudioMode = CinemaAudioMode.DEVICE,
    val generatedDepth: Boolean = false,
    val depthSynthesis: DepthSynthesis = DepthSynthesis.EDGE_AWARE,
    val depthStrength: Float = DEFAULT_DEPTH_STRENGTH,
    val depthModel: DepthModel = DepthModel.ZIP_DEPTH,
) {
    val presetDepth get() = CinemaPresetDepth(generatedDepth, depthStrength, depthSynthesis, depthModel)
}

internal data class CinemaInteraction(
    val pinchOnly: Boolean = false,
    val follow: Boolean = false,
    val palmEnabled: Boolean = false,
    val holdMillis: Int = 1000,
)

internal sealed interface CinemaSetting : CinemaMessage.Intent {
    data class OverlayOnPinch(val enabled: Boolean) : CinemaSetting
    data class Follow(val enabled: Boolean) : CinemaSetting
    data class PalmShortcut(val enabled: Boolean) : CinemaSetting
    data class PalmHold(val millis: Int) : CinemaSetting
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
    val clearView: CinemaClearView = CinemaClearView.Visible,
    val depthRetry: Int = 0,
    val audioStatus: SpeakerStatus = SpeakerStatus.OFF,
)

internal sealed interface CinemaClearView {
    data object Visible : CinemaClearView
    data class Hidden(val resumePlayback: Boolean) : CinemaClearView
}

internal data class CinemaPlaybackEffect(val movie: CinemaMovie, val play: Boolean)

internal sealed interface CinemaMessage {
    sealed interface Intent : CinemaMessage {
        data class ShowPanel(val panel: CinemaPanel) : Intent
        data class SetAudio(val movie: CinemaMovie, val mode: CinemaAudioMode) : Intent
        data class SetDepth(val movie: CinemaMovie, val enabled: Boolean) : Intent
        data class SetDepthStrength(val movie: CinemaMovie, val strength: Float) : Intent
        data class ToggleToolbarDepth(val movie: CinemaMovie, val retryFailed: Boolean = false) : Intent
        data class ToggleDepthComparison(val movie: CinemaMovie) : Intent
        data class SelectDepthSynthesis(val movie: CinemaMovie, val synthesis: DepthSynthesis) : Intent
        data class SelectDepthModel(val movie: CinemaMovie, val model: DepthModel) : Intent
        data class ToggleClearView(val movie: CinemaMovie?, val resumePlayback: Boolean) : Intent
        data object BeginCenter : Intent
        data object CancelCenter : Intent
        data class EditPreset(val edit: CinemaPresetIntent) : Intent
    }

    sealed interface Event : CinemaMessage {
        data class Opened(val movie: CinemaMovie?) : Event
        data class Restored(val movie: CinemaMovie?, val configuration: CinemaConfiguration) : Event
        data class PlacementCommitted(val movie: CinemaMovie, val placement: CinemaPlacement) : Event
        data class AudioChanged(val movie: CinemaMovie, val mode: CinemaAudioMode, val status: SpeakerStatus) : Event
        data class LayoutApplied(
            val movie: CinemaMovie,
            val placement: CinemaPlacement,
            val audio: CinemaAudioMode?,
            val depth: CinemaPresetDepth? = null,
        ) : Event
        data object OverlayDismissed : Event
        data object SceneDetached : Event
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
        }
    })
    is CinemaMessage.Intent.SetAudio -> if (state.movie == message.movie && state.configuration.audio != message.mode) {
        state.copy(configuration = state.configuration.copy(audio = message.mode), audioStatus = SpeakerStatus.OFF)
    } else state
    is CinemaMessage.Intent.SetDepth -> if (state.movie == message.movie) {
        state.copy(configuration = state.configuration.copy(generatedDepth = message.enabled), compareIn2d = false)
    } else state
    is CinemaMessage.Intent.SetDepthStrength -> if (state.movie == message.movie && message.strength.isFinite()) {
        state.copy(configuration = state.configuration.copy(depthStrength = message.strength.coerceIn(.1f, 1f)))
    } else state
    is CinemaMessage.Intent.ToggleToolbarDepth -> when {
        state.movie != message.movie -> state
        !state.configuration.generatedDepth -> state.copy(
            configuration = state.configuration.copy(generatedDepth = true), compareIn2d = false,
        )
        message.retryFailed -> state.copy(compareIn2d = false, depthRetry = state.depthRetry + 1)
        else -> state.copy(compareIn2d = !state.compareIn2d)
    }
    is CinemaMessage.Intent.SelectDepthSynthesis -> if (state.movie == message.movie) {
        state.copy(configuration = state.configuration.copy(depthSynthesis = message.synthesis))
    } else state
    is CinemaMessage.Intent.SelectDepthModel -> if (state.movie == message.movie && state.configuration.depthModel != message.model) {
        state.copy(configuration = state.configuration.copy(depthModel = message.model))
    } else state
    is CinemaMessage.Intent.ToggleDepthComparison -> if (state.movie == message.movie && state.configuration.generatedDepth) {
        state.copy(compareIn2d = !state.compareIn2d)
    } else state
    is CinemaMessage.Intent.ToggleClearView -> if (state.movie == message.movie && message.movie != null) {
        val clearView = when (state.clearView) {
            CinemaClearView.Visible -> CinemaClearView.Hidden(message.resumePlayback)
            is CinemaClearView.Hidden -> CinemaClearView.Visible
        }
        state.copy(clearView = clearView)
    } else state
    CinemaMessage.Event.SceneDetached -> state.copy(clearView = CinemaClearView.Visible)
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
        depthRetry = 0,
        clearView = CinemaClearView.Visible,
        audioStatus = SpeakerStatus.OFF,
    )
    is CinemaMessage.Event.PlacementCommitted -> if (state.movie == message.movie) {
        val placement = message.placement.copy(profile = state.configuration.placement?.profile ?: message.placement.profile)
        state.copy(configuration = state.configuration.copy(placement = placement))
    } else state
    is CinemaMessage.Event.LayoutApplied -> if (state.movie == message.movie) {
        val audio = message.audio ?: state.configuration.audio
        state.copy(
            configuration = state.configuration.copy(
                placement = message.placement,
                audio = audio,
                generatedDepth = message.depth?.enabled ?: state.configuration.generatedDepth,
                depthSynthesis = message.depth?.synthesis ?: state.configuration.depthSynthesis,
                depthStrength = message.depth?.strength ?: state.configuration.depthStrength,
                depthModel = message.depth?.model ?: state.configuration.depthModel,
            ),
            compareIn2d = state.compareIn2d && message.depth == null,
            audioStatus = if (audio == state.configuration.audio) state.audioStatus else SpeakerStatus.OFF,
            interaction = state.interaction.copy(follow = false),
        )
    } else state
    is CinemaMessage.Event.AudioChanged -> if (state.movie == message.movie && state.configuration.audio == message.mode) {
        state.copy(audioStatus = message.status)
    } else state
    CinemaMessage.Event.OverlayDismissed -> state.copy(panel = CinemaPanel.Toolbar)
}

internal fun clearViewEffect(current: CinemaState, next: CinemaState): CinemaPlaybackEffect? {
    val movie = next.movie ?: return null
    if (current.movie != movie || current.clearView == next.clearView) return null
    return when (val clearView = current.clearView) {
        CinemaClearView.Visible -> CinemaPlaybackEffect(movie, play = false)
        is CinemaClearView.Hidden -> CinemaPlaybackEffect(movie, play = true).takeIf { clearView.resumePlayback }
    }
}
