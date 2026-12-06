package com.tomdroid.auramediaplayer.music

import android.net.Uri
import androidx.annotation.OptIn
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.tomdroid.auramediaplayer.playback.LocalPlayerFactory
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

@OptIn(UnstableApi::class)
@HiltViewModel
internal class MusicViewModel @Inject constructor(
    private val repository: MusicRepository,
    factory: LocalPlayerFactory,
    private val lookahead: MusicLookahead,
) : ViewModel() {
    internal val spectrum = MusicSpectrum()
    private val player = factory.music(spectrum, spectrum::bufferStartsAt)
    private val initialPlaylists = repository.playlists().ifEmpty { listOf(Playlist.create("My playlist")) }
    private val mutableState = MutableStateFlow(MusicState(
        intensity = repository.intensity,
        playlists = initialPlaylists,
        selectedId = initialPlaylists.firstOrNull { it.id == repository.selectedPlaylist }?.id ?: initialPlaylists.first().id,
    ))
    val state = mutableState.asStateFlow()
    val position get() = player.currentPosition.coerceAtLeast(0L)
    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    val transportPosition = state
        .map { TransportClock(it.currentId, it.playing, it.seekRevision) }
        .distinctUntilChanged()
        .flatMapLatest { clock ->
            flow {
                emit(position)
                while (clock.playing) {
                    delay(220)
                    emit(position)
                }
            }
        }

    private data class TransportClock(val id: String?, val playing: Boolean, val seekRevision: Int)
    private var pendingUris = emptySet<String>()
    private data class PreviewRequest(val uri: String, val id: String, val seekRevision: Int)
    private data class PreviewWindow(val request: PreviewRequest, val frames: List<TimedAudioFrame>)
    private var preview: PreviewWindow? = null

    private fun MusicState.previewRequest(): PreviewRequest? {
        if (!wantsPlayback) return null
        val song = queue.firstOrNull { it.id == currentId } ?: return null
        return PreviewRequest(song.uri, song.id, seekRevision)
    }

    private suspend fun updatePreview(request: PreviewRequest?) {
        if (request == null || preview?.request != request) preview = null
        if (request == null) return
        val cached = preview?.frames.orEmpty()
        val start = maxOf((position - 650L).coerceAtLeast(0L), (cached.lastOrNull()?.time ?: -1L) + 1)
        lookahead.chunks(Uri.parse(request.uri), start)
            .catch { error -> android.util.Log.d("MusicPreview", "Using live audio for cue timing: ${error.javaClass.simpleName}") }
            .collect { chunk ->
                val now = position
                val frames = (preview?.frames.orEmpty() + chunk).filter { it.time >= now - 1050L }
                preview = PreviewWindow(request, frames)
                while (chunk.last().time - position > RHYTHM_LEAD_MS + 800L) delay(125)
            }
    }

    fun accept(intent: MusicIntent) {
        when (intent) {
            is MusicIntent.SetIntensity -> {
                repository.intensity = intent.value
                mutableState.value = mutableState.value.copy(intensity = intent.value)
            }
            is MusicIntent.Choose -> choose(intent.id)
            is MusicIntent.Create -> create(intent.name)
            is MusicIntent.Rename -> rename(intent.name)
            MusicIntent.Delete -> deleteSelected()
            is MusicIntent.Move -> move(intent.index, intent.offset)
            is MusicIntent.Remove -> remove(intent.index)
            is MusicIntent.AddSongs -> addSongs(intent.id, intent.uris)
            is MusicIntent.Play -> play(intent.index)
            is MusicIntent.PlayShared -> playShared(intent.track)
            MusicIntent.Toggle -> toggle()
            MusicIntent.Previous -> previous()
            MusicIntent.Next -> next()
            is MusicIntent.Seek -> seek(intent.position)
            MusicIntent.Pause -> pause()
        }
    }

    init {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                mutableState.value = mutableState.value.copy(
                    seekRevision = mutableState.value.seekRevision + if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) 1 else 0,
                    currentId = player.currentMediaItem?.mediaId,
                    playing = player.isPlaying,
                    wantsPlayback = player.playWhenReady && player.playerError == null && player.playbackState != Player.STATE_ENDED,
                    duration = player.duration.coerceAtLeast(0),
                )
            }
            override fun onPlayerError(exception: PlaybackException) {
                val message = if (state.value.sharedTrack != null) "Can’t play this track from the Mac. Check Aura Share."
                    else "Couldn’t play this track. If the file moved, remove it and add it again."
                mutableState.value = state.value.copy(error = message)
            }
        })
        if (repository.selectedPlaylist == null) save()
        loadSelected(state.value)
        viewModelScope.launch {
            state.map { it.previewRequest() }.distinctUntilChanged().collectLatest(::updatePreview)
        }
    }

    private fun Song.item() = MediaItem.Builder().setMediaId(id).setUri(uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(name).build()).build()

    private fun loadSelected(selection: MusicState) {
        mutableState.value = selection.copy(sharedTrack = null, error = null)
        player.pause()
        player.setMediaItems(selection.selected.songs.map { it.item() })
    }
    private fun save() = state.value.let { repository.save(it.playlists, it.selectedId) }
    private fun replace(list: Playlist) {
        val current = state.value
        mutableState.value = current.copy(playlists = current.playlists.map { if (it.id == list.id) list else it })
        save()
    }
    private fun choose(id: String) {
        val current = state.value
        if ((id == current.selectedId && current.sharedTrack == null) || current.playlists.none { it.id == id }) return
        select(current.copy(selectedId = id))
    }
    private fun create(name: String) {
        if (name.isBlank()) return
        val list = Playlist.create(name)
        val current = state.value
        select(current.copy(playlists = current.playlists + list, selectedId = list.id))
    }
    private fun rename(name: String) {
        if (name.isNotBlank()) replace(state.value.selected.copy(name = name.trim()))
    }
    private fun deleteSelected() {
        val current = state.value
        val remaining = current.playlists.filterNot { it.id == current.selectedId }.ifEmpty { listOf(Playlist.create("My playlist")) }
        select(current.copy(playlists = remaining, selectedId = remaining.first().id))
        releaseUnused(current.selected.songs.map { it.uri })
    }
    private fun select(selection: MusicState) {
        loadSelected(selection)
        save()
    }

    private fun move(index: Int, offset: Int) {
        val current = state.value
        val changed = current.selected.move(index, index + offset)
        if (changed === current.selected) return
        if (current.sharedTrack == null) player.moveMediaItem(index, index + offset)
        replace(changed)
    }
    private fun remove(index: Int) {
        val current = state.value
        val song = current.selected.songs.getOrNull(index) ?: return
        if (current.sharedTrack == null) player.removeMediaItem(index)
        replace(current.selected.copy(songs = current.selected.songs.filterNot { it.id == song.id }))
        releaseUnused(listOf(song.uri))
    }
    private fun releaseUnused(uris: List<String>) {
        val keep = state.value.playlists.flatMap { it.songs }.mapTo(mutableSetOf()) { it.uri }
        keep.addAll(pendingUris)
        repository.releaseUnused(uris, keep)
    }
    private fun addSongs(id: String, uris: List<Uri>) {
        if (uris.isEmpty() || state.value.importing) return
        pendingUris = uris.mapTo(mutableSetOf()) { it.toString() }
        mutableState.value = state.value.copy(importing = true)
        viewModelScope.launch {
            try {
                val songs = repository.importSongs(uris)
                val current = state.value
                val target = current.playlists.firstOrNull { it.id == id }
                if (target != null) {
                    if (current.selectedId == id && current.sharedTrack == null) player.addMediaItems(songs.map { it.item() })
                    replace(target.copy(songs = target.songs + songs))
                }
                val error = if (songs.size < uris.distinct().size) "Some files could not be saved. Choose them from local storage." else null
                mutableState.value = state.value.copy(error = error)
            } finally {
                val completed = pendingUris
                pendingUris = emptySet()
                releaseUnused(completed.toList())
                mutableState.value = state.value.copy(importing = false)
            }
        }
    }
    private fun playShared(track: SharedMusicTrack) {
        val song = Song(track.uri.toString(), track.uri.toString(), track.title)
        mutableState.value = mutableState.value.copy(sharedTrack = song, error = null)
        player.setMediaItem(song.item())
        player.prepare()
        player.play()
    }

    private fun play(index: Int) {
        val current = state.value
        if (index !in current.selected.songs.indices) return
        if (current.sharedTrack != null) loadSelected(current)
        else mutableState.value = current.copy(error = null)
        player.seekTo(index, 0)
        player.prepare()
        player.play()
    }
    private fun toggle() {
        val current = state.value
        if (current.queue.isEmpty()) return
        if (current.wantsPlayback) player.pause() else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0, 0)
            mutableState.value = current.copy(error = null)
            player.prepare()
            player.play()
        }
    }
    private fun previous() {
        if (position > 3000 || !player.hasPreviousMediaItem()) player.seekTo(0) else player.seekToPreviousMediaItem()
    }
    private fun next() {
        if (player.hasNextMediaItem()) player.seekToNextMediaItem()
    }
    private fun seek(ms: Long) = player.seekTo(ms.coerceIn(0, state.value.duration))
    private fun pause() = player.pause()
    fun audioFrame(positionMs: Long = position) =
        if (mutableState.value.playing) spectrum.frameAt(positionMs) else AudioFrame.Quiet

    fun rhythmAt(positionMs: Long, style: RhythmStyle) =
        visualAudio().rhythmAt(positionMs, style)

    fun visualAudio(): VisualAudio {
        val state = mutableState.value
        val frames = preview?.takeIf {
            it.request.id == state.currentId && it.request.seekRevision == state.seekRevision
        }?.frames.orEmpty()
        return VisualAudio(position, System.nanoTime(), state.duration, state.playing, state.currentId == null,
            spectrum.visualHistory(), frames, state.intensity)
    }

    fun levels() = audioFrame().levels
    internal fun usePointSources(active: Boolean) {
        val volume = if (active) 0f else 1f
        if (player.volume != volume) player.volume = volume
    }

    override fun onCleared() = player.release()
}
