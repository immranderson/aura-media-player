package com.tomdroid.auramediaplayer.playback

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.view.Surface
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
@HiltViewModel
class LocalPlayback @Inject constructor(
    @param:ApplicationContext private val app: Context,
    private val player: Player,
    val decodedAudio: DecodedAudio,
    private val library: VideoLibrary,
) : ViewModel() {
    val audioPosition get() = player.currentPosition.coerceAtLeast(0L)
    var audioRevision by mutableStateOf(0)
        private set

    fun useSpatialOutput(active: Boolean) {
        val volume = if (active) 0f else 1f
        if (player.volume != volume) player.volume = volume
    }

    fun play() = player.play()
    fun pause() = player.pause()

    fun hasTrackOverride(group: Tracks.Group): Boolean =
        player.trackSelectionParameters.overrides.containsKey(group.mediaTrackGroup)

    private var windowSurface: Surface? = null
    private var cinemaSurface: Surface? = null
    private var outputSurface: Surface? = null

    fun windowOutput(surface: Surface, attached: Boolean) {
        if (attached) windowSurface = surface else if (windowSurface === surface) windowSurface = null
        updateOutput()
    }

    fun cinemaOutput(surface: Surface, attached: Boolean) {
        if (attached) cinemaSurface = surface else if (cinemaSurface === surface) cinemaSurface = null
        updateOutput()
    }

    private fun updateOutput() {
        val next = cinemaSurface ?: windowSurface
        if (outputSurface === next) return
        outputSurface = next
        player.setVideoSurface(next)
    }

    var openSequence by mutableStateOf(0)
        private set

    private var titleLookup: Job? = null

    var title by mutableStateOf<String?>(null)
        private set
    var aspectRatio by mutableStateOf(DEFAULT_ASPECT_RATIO)
        private set
    private val stereoPrefs = app.getSharedPreferences("video_stereo", 0)
    var nightListening by mutableStateOf(stereoPrefs.getBoolean("nightListening", false))
        private set
    fun toggleNightListening() {
        nightListening = !nightListening
        decodedAudio.nightListening.value = nightListening
        stereoPrefs.edit().putBoolean("nightListening", nightListening).apply()
    }
    var captionStyle by mutableStateOf(CaptionStyle(
        stereoPrefs.getFloat("captionSize", .0533f), stereoPrefs.getFloat("captionOpacity", .8f),
        stereoPrefs.getFloat("captionBottom", .08f)))
        private set
    fun styleCaptions(style: CaptionStyle) {
        captionStyle = style
        stereoPrefs.edit().putFloat("captionSize", style.size).putFloat("captionOpacity", style.opacity)
            .putFloat("captionBottom", style.bottom).apply()
    }
    var subtitleDelay by mutableStateOf(0)
        private set
    fun shiftSubtitles(delta: Int) {
        val uri = documentUri ?: return
        subtitleDelay = (subtitleDelay + delta).coerceIn(-5000, 5000)
        decodedAudio.subtitleDelayMs.value = subtitleDelay
        stereoPrefs.edit().putInt("subtitleDelay:$uri", subtitleDelay).apply()
    }
    var documentUri by mutableStateOf<String?>(null)
        private set
    val recents = library.recents
    private var restoreTracks = false
    private var taggedSbs by mutableStateOf(false)
    private var pixelAspect by mutableStateOf(1f)
    var stereoChoice by mutableStateOf(StereoLayout.AUTO)
        private set
    val detectedStereo get() = detectStereo(title, taggedSbs, aspectRatio / pixelAspect)
    val stereo get() = if (stereoChoice == StereoLayout.AUTO) detectedStereo else stereoChoice
    val eyeAspect get() = stereo.eyeAspect(aspectRatio, pixelAspect)

    fun chooseStereo(choice: StereoLayout) {
        val key = documentUri ?: return
        stereoChoice = choice
        stereoPrefs.edit().apply {
            if (choice == StereoLayout.AUTO) remove(key) else putString(key, choice.name)
        }.apply()
    }

    var tracks by mutableStateOf(Tracks.EMPTY)
        private set
    var cues by mutableStateOf(emptyList<Cue>())
        private set

    fun selectTrack(type: Int, group: Tracks.Group?, index: Int = 0) {
        if (group != null && (group !in tracks.groups || group.type != type || !group.isTrackSupported(index))) return
        val parameters = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
            .setTrackTypeDisabled(type, group == null && type == C.TRACK_TYPE_TEXT)
        if (group != null) parameters.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
        player.trackSelectionParameters = parameters.build()
        if (group != null && player.playerError != null) {
            error = null
            player.prepare()
            player.play()
        }
        if (type == C.TRACK_TYPE_TEXT) cues = emptyList()
        documentUri?.let { key ->
            stereoPrefs.edit().putString("track:$type:$key", group?.let { trackKey(it, index) }).apply()
        }
    }

    private fun trackKey(group: Tracks.Group, index: Int): String {
        val format = group.getTrackFormat(index)
        return org.json.JSONArray(listOf(format.id, format.language, format.label,
            format.sampleMimeType, format.channelCount, tracks.groups.indexOf(group), index)).toString()
    }

    private fun restoreTrackChoices() {
        val key = documentUri ?: return
        for (type in listOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT)) {
            val wanted = stereoPrefs.getString("track:$type:$key", null) ?: continue
            for (group in tracks.groups.filter { it.type == type }) {
                val index = (0 until group.length).firstOrNull {
                    group.isTrackSupported(it) && trackKey(group, it) == wanted
                } ?: continue
                selectTrack(type, group, index)
                break
            }
        }
    }

    var error by mutableStateOf<String?>(null)
        private set
    var audioUnavailable by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    var wantsToPlay by mutableStateOf(false)
        private set
    var ended by mutableStateOf(false)
        private set
    var seekable by mutableStateOf(false)
        private set
    var duration by mutableStateOf(0L)
        private set
    var position by mutableStateOf(0L)
        private set

    init {
        decodedAudio.nightListening.value = nightListening
        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    pixelAspect = videoSize.pixelWidthHeightRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
                    aspectRatio = videoSize.width * pixelAspect / videoSize.height
                }
            }

            override fun onPlayerError(exception: PlaybackException) {
                error = when (exception.errorCode) {
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                    PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> app.getString(R.string.error_open_video)
                    else -> if (documentUri?.startsWith("aura-mac:") == true &&
                        exception.errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) {
                        app.getString(R.string.error_mac_stream)
                    } else app.getString(R.string.error_playback) + " · " + exception.errorCodeName
                }
            }

            override fun onCues(cueGroup: CueGroup) { cues = cueGroup.cues }

            override fun onTracksChanged(tracks: Tracks) {
                this@LocalPlayback.tracks = tracks
                if (restoreTracks && tracks.groups.isNotEmpty()) {
                    restoreTracks = false
                    restoreTrackChoices()
                }
                taggedSbs = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.any { group ->
                    (0 until group.length).any { group.isTrackSelected(it) &&
                        group.getTrackFormat(it).stereoMode == C.STEREO_MODE_LEFT_RIGHT }
                }
                audioUnavailable = tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO)
                if (tracks.groups.isNotEmpty() && !tracks.isTypeSupported(C.TRACK_TYPE_VIDEO)) {
                    error = app.getString(R.string.error_playback)
                    player.pause()
                }
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) audioRevision++
                playing = player.isPlaying
                wantsToPlay = player.playWhenReady
                buffering = player.playbackState == Player.STATE_BUFFERING
                ended = player.playbackState == Player.STATE_ENDED
                seekable = player.isCurrentMediaItemSeekable
                updateProgress()
            }
        })
    }

    private var selection: Job? = null
    private var remainingEpisodes = emptyList<RecentVideo>()
    var nextEpisode by mutableStateOf<RecentVideo?>(null)
        private set
    var nextDismissed by mutableStateOf(false)
        private set

    fun dismissNext(stop: Boolean) {
        nextDismissed = true
        if (stop) { remainingEpisodes = emptyList(); nextEpisode = null }
    }

    fun playNext() {
        val next = remainingEpisodes.firstOrNull() ?: return
        remainingEpisodes = remainingEpisodes.drop(1)
        openVideo(Uri.parse(next.uri), next.title)
    }

    fun open(uri: Uri) {
        selection?.cancel()
        remainingEpisodes = emptyList()
        openVideo(uri, sharedTitle = null)
    }

    suspend fun folder(tree: Uri) = library.folder(tree)

    fun openSelection(uris: List<Uri>) {
        if (uris.isEmpty()) return
        open(uris.first())
        if (uris.size == 1) return
        val revision = openSequence
        selection = viewModelScope.launch {
            val files = withContext(Dispatchers.IO) { uris.map { uri ->
                val name = runCatching { app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),
                    null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
                RecentVideo(uri.toString(), name ?: uri.lastPathSegment.orEmpty())
            } }
            if (revision == openSequence) {
                remainingEpisodes = followingEpisodes(files.first(), files)
                nextEpisode = remainingEpisodes.firstOrNull()
            }
        }
    }

    fun openShared(uri: Uri, title: String, siblings: List<RecentVideo> = emptyList()) {
        selection?.cancel()
        remainingEpisodes = followingEpisodes(RecentVideo(uri.toString(), title), siblings)
        openVideo(uri, sharedTitle = title)
    }

    private fun openVideo(uri: Uri, sharedTitle: String?) {
        openSequence++
        nextDismissed = false
        nextEpisode = remainingEpisodes.firstOrNull()
        tracks = Tracks.EMPTY
        cues = emptyList()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO).clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        val key = uri.normalizeScheme().toString()
        documentUri = key
        subtitleDelay = stereoPrefs.getInt("subtitleDelay:$key", 0)
        decodedAudio.subtitleDelayMs.value = subtitleDelay
        stereoChoice = StereoLayout.entries.find { it.name == stereoPrefs.getString(key, null) } ?: StereoLayout.AUTO
        taggedSbs = false
        pixelAspect = 1f
        titleLookup?.cancel()
        title = sharedTitle ?: app.getString(R.string.untitled_video)
        if (sharedTitle != null && uri.scheme == "content") library.remember(uri, sharedTitle)
        if (sharedTitle == null) {
            library.remember(uri, uri.lastPathSegment?.substringAfterLast('/') ?: title.orEmpty())
            titleLookup = viewModelScope.launch {
                title = withContext(Dispatchers.IO) {
                    runCatching {
                        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    }.getOrNull()?.takeIf { it.isNotBlank() } ?: app.getString(R.string.untitled_video)
                }
                if (documentUri == key) library.remember(uri, title ?: app.getString(R.string.untitled_video))
            }
        }
        error = null
        audioUnavailable = false
        aspectRatio = DEFAULT_ASPECT_RATIO
        player.setMediaItem(MediaItem.fromUri(uri))
        restoreTracks = true
        player.prepare()
        player.play()
        updateProgress()
    }

    fun togglePlayback() {
        when {
            ended -> {
                player.seekTo(0)
                player.play()
            }
            wantsToPlay -> player.pause()
            else -> player.play()
        }
    }

    fun seekTo(value: Long) {
        if (!seekable || duration <= 0L) return
        player.seekTo(value.coerceIn(0L, duration))
        updateProgress()
    }

    fun updateProgress() {
        duration = player.duration.coerceAtLeast(0L)
        position = player.currentPosition.coerceAtLeast(0L)
    }

    override fun onCleared() = player.release()

    private companion object {
        const val DEFAULT_ASPECT_RATIO = 16f / 9f
    }
}
