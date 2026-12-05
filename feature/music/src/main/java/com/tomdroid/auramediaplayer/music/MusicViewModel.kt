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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

data class SharedMusicTrack(val uri: Uri, val title: String)

internal data class MusicState(
    val playlists: List<Playlist>,
    val selectedId: String,
    val currentId: String? = null,
    val playing: Boolean = false,
    val wantsPlayback: Boolean = false,
    val duration: Long = 0,
    val error: String? = null,
    val seekRevision: Int = 0,
    val importing: Boolean = false,
    val sharedTrack: Song? = null,
) {
    val selected get() = playlists.first { it.id == selectedId }
    val queue get() = sharedTrack?.let(::listOf) ?: selected.songs
}

internal sealed interface MusicIntent {
    data class Choose(val id: String) : MusicIntent
    data class Create(val name: String) : MusicIntent
    data class Rename(val name: String) : MusicIntent
    data object Delete : MusicIntent
    data class Move(val index: Int, val offset: Int) : MusicIntent
    data class Remove(val index: Int) : MusicIntent
    data class AddSongs(val id: String, val uris: List<Uri>) : MusicIntent
    data class Play(val index: Int) : MusicIntent
    data class PlayShared(val track: SharedMusicTrack) : MusicIntent
    data object Toggle : MusicIntent
    data object Previous : MusicIntent
    data object Next : MusicIntent
    data class Seek(val position: Long) : MusicIntent
    data object Pause : MusicIntent
}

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
        playlists = initialPlaylists,
        selectedId = initialPlaylists.firstOrNull { it.id == repository.selectedPlaylist }?.id ?: initialPlaylists.first().id,
    ))
    val state = mutableState.asStateFlow()
    private var playlists
        get() = mutableState.value.playlists
        set(value) { mutableState.value = mutableState.value.copy(playlists = value) }
    private var selectedId
        get() = mutableState.value.selectedId
        set(value) { mutableState.value = mutableState.value.copy(selectedId = value) }
    private var currentId
        get() = mutableState.value.currentId
        set(value) { mutableState.value = mutableState.value.copy(currentId = value) }
    private var playing
        get() = mutableState.value.playing
        set(value) { mutableState.value = mutableState.value.copy(playing = value) }
    private var wantsPlayback
        get() = mutableState.value.wantsPlayback
        set(value) { mutableState.value = mutableState.value.copy(wantsPlayback = value) }
    private var duration
        get() = mutableState.value.duration
        set(value) { mutableState.value = mutableState.value.copy(duration = value) }
    private var error
        get() = mutableState.value.error
        set(value) { mutableState.value = mutableState.value.copy(error = value) }
    private var seekRevision
        get() = mutableState.value.seekRevision
        set(value) { mutableState.value = mutableState.value.copy(seekRevision = value) }
    private var importing
        get() = mutableState.value.importing
        set(value) { mutableState.value = mutableState.value.copy(importing = value) }
    private val selected get() = mutableState.value.selected
    val position get() = player.currentPosition.coerceAtLeast(0L)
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
                    seekRevision = seekRevision + if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) 1 else 0,
                    currentId = player.currentMediaItem?.mediaId,
                    playing = player.isPlaying,
                    wantsPlayback = player.playWhenReady && player.playerError == null && player.playbackState != Player.STATE_ENDED,
                    duration = player.duration.coerceAtLeast(0),
                )
            }
            override fun onPlayerError(exception: PlaybackException) {
                error = if (mutableState.value.sharedTrack != null) "Can’t play this track from the Mac. Check Aura Share."
                    else "Couldn’t play this track. If the file moved, remove it and add it again."
            }
        })
        if (repository.selectedPlaylist == null) save()
        loadSelected()
        viewModelScope.launch {
            state.map { it.previewRequest() }.distinctUntilChanged().collectLatest(::updatePreview)
        }
    }

    private fun Song.item() = MediaItem.Builder().setMediaId(id).setUri(uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(name).build()).build()

    private fun loadSelected() {
        mutableState.value = mutableState.value.copy(sharedTrack = null)
        player.pause()
        player.setMediaItems(selected.songs.map { it.item() })
        error = null
    }
    private fun save() = repository.save(playlists, selectedId)
    private fun replace(list: Playlist) {
        playlists = playlists.map { if (it.id == list.id) list else it }
        save()
    }
    private fun choose(id: String) {
        if ((id == selectedId && mutableState.value.sharedTrack == null) || playlists.none { it.id == id }) return
        selectedId = id
        loadSelected()
        save()
    }
    private fun create(name: String) {
        if (name.isBlank()) return
        val list = Playlist.create(name)
        playlists = playlists + list
        choose(list.id)
    }
    private fun rename(name: String) {
        if (name.isNotBlank()) replace(selected.copy(name = name.trim()))
    }
    private fun deleteSelected() {
        val deleted = selected
        val remaining = playlists.filterNot { it.id == deleted.id }.ifEmpty { listOf(Playlist.create("My playlist")) }
        mutableState.value = mutableState.value.copy(playlists = remaining, selectedId = remaining.first().id)
        loadSelected()
        save()
        releaseUnused(deleted.songs.map { it.uri })
    }
    private fun move(index: Int, offset: Int) {
        val changed = selected.move(index, index + offset)
        if (changed === selected) return
        if (mutableState.value.sharedTrack == null) player.moveMediaItem(index, index + offset)
        replace(changed)
    }
    private fun remove(index: Int) {
        val song = selected.songs.getOrNull(index) ?: return
        if (mutableState.value.sharedTrack == null) player.removeMediaItem(index)
        replace(selected.copy(songs = selected.songs.filterNot { it.id == song.id }))
        releaseUnused(listOf(song.uri))
    }
    private fun releaseUnused(uris: List<String>) {
        val keep = playlists.flatMap { it.songs }.mapTo(mutableSetOf()) { it.uri }
        keep.addAll(pendingUris)
        repository.releaseUnused(uris, keep)
    }
    private fun addSongs(id: String, uris: List<Uri>) {
        if (uris.isEmpty() || importing) return
        pendingUris = uris.mapTo(mutableSetOf()) { it.toString() }
        importing = true
        viewModelScope.launch {
            try {
                val songs = repository.importSongs(uris)
                val target = playlists.firstOrNull { it.id == id }
                if (target != null) {
                    if (selectedId == id && mutableState.value.sharedTrack == null) player.addMediaItems(songs.map { it.item() })
                    replace(target.copy(songs = target.songs + songs))
                }
                error = if (songs.size < uris.distinct().size) "Some files could not be saved. Choose them from local storage." else null
            } finally {
                val completed = pendingUris
                pendingUris = emptySet()
                releaseUnused(completed.toList())
                importing = false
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
        if (index !in selected.songs.indices) return
        if (mutableState.value.sharedTrack != null) loadSelected()
        error = null
        player.seekTo(index, 0)
        player.prepare()
        player.play()
    }
    private fun toggle() {
        if (mutableState.value.queue.isEmpty()) return
        if (wantsPlayback) player.pause() else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0, 0)
            error = null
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
    private fun seek(ms: Long) = player.seekTo(ms.coerceIn(0, duration))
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
            spectrum.visualHistory(), frames)
    }

    fun levels() = audioFrame().levels
    internal fun usePointSources(active: Boolean) {
        val volume = if (active) 0f else 1f
        if (player.volume != volume) player.volume = volume
    }

    override fun onCleared() = player.release()
}
