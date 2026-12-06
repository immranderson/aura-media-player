package com.tomdroid.auramediaplayer.music

import android.net.Uri

data class SharedMusicTrack(val uri: Uri, val title: String)

internal enum class MotionIntensity(val speed: Float) { Calm(.48f), Standard(1f), Energetic(1.35f) }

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
    val intensity: MotionIntensity = MotionIntensity.Standard,
    val sharedTrack: Song? = null,
) {
    val selected get() = playlists.first { it.id == selectedId }
    val queue get() = sharedTrack?.let(::listOf) ?: selected.songs
}

internal sealed interface MusicIntent {
    data class SetIntensity(val value: MotionIntensity) : MusicIntent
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
