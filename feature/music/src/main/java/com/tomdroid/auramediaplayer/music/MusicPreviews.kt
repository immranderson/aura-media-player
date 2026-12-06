package com.tomdroid.auramediaplayer.music

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerRoute
import com.tomdroid.auramediaplayer.playerui.theme.AuraMediaPlayerTheme

private val samplePlaylist = Playlist("favorites", "Favorites", listOf(
    Song("one", "", "Night Drive"),
    Song("two", "", "Blue Hour"),
    Song("three", "", "Low Orbit"),
))

@Preview(name = "Playlists", widthDp = 800, heightDp = 460)
@Composable
internal fun MusicPlaylistsPreview() = PreviewMusic(ListeningState())

@Preview(name = "Full Space controls", widthDp = 800, heightDp = 460)
@Composable
internal fun MusicListeningPreview() = PreviewMusic(ListeningState(
    presentation = ListeningPresentation(page = MusicPage.LISTEN, space = ListeningSpaceMode.Immersive(returnToWindow = true)),
    scene = ListeningScene.HELIX,
))

@Preview(name = "Terrarium controls", widthDp = 800, heightDp = 460)
@Composable
internal fun MusicTerrariumsPreview() = PreviewMusic(ListeningState(
    presentation = ListeningPresentation(page = MusicPage.LISTEN, space = ListeningSpaceMode.Immersive(returnToWindow = true)),
    scene = ListeningScene.GARDEN,
    gardens = listOf(Garden(1, GardenStyle.SPEAKER, SpeakerRoute.LEFT), Garden(2, GardenStyle.NEBULA, SpeakerRoute.MIX)),
))

@Composable
private fun PreviewMusic(listening: ListeningState) {
    val music = MusicState(
        playlists = listOf(samplePlaylist), selectedId = samplePlaylist.id,
        currentId = "one", wantsPlayback = true, duration = 220_000L,
    )
    AuraMediaPlayerTheme {
        MusicScreen(
            music, listening, listening.scene, hasXrSession = true, inSpace = listening.presentation.fullSpace,
            ready = true, onListen = {}, onAddSongs = {}, onOpenMac = {},
            onListening = {}, onPlayback = {},
            preview = { androidx.compose.foundation.layout.Box(it.background(MaterialTheme.colorScheme.surfaceVariant)) },
            transport = { MusicTransport(music, 74_000L) {} },
        )
    }
}
