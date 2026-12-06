package com.tomdroid.auramediaplayer.music

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun MusicScreen(
    music: MusicState,
    listening: ListeningState,
    visual: ListeningScene,
    hasXrSession: Boolean,
    inSpace: Boolean,
    ready: Boolean,
    onListen: () -> Unit,
    onAddSongs: () -> Unit,
    onOpenMac: (() -> Unit)?,
    onListening: (ListeningIntent) -> Unit,
    onPlayback: (MusicIntent) -> Unit,
    preview: @Composable (Modifier) -> Unit,
    transport: @Composable () -> Unit,
) {
    val panel = listening.presentation
    val library = panel.page == MusicPage.PLAYLISTS
    val backgroundGesture = if (inSpace) {
        Modifier.listeningPanelGesture(onToggle = { onListening(ListeningIntent.ToggleControls) })
    } else Modifier
    Surface(Modifier.fillMaxSize().then(backgroundGesture)) {
        Column(Modifier.safeDrawingPadding().fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Music", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (panel.fullSpace) {
                    TextButton(onClick = { onListening(ListeningIntent.LeaveSpace) }) { Text("Exit listening space") }
                }
                onOpenMac?.let { TextButton(onClick = it) { Text("Mac media") } }
                TextButton(onClick = { onListening(ListeningIntent.OpenVideo) }) { Text("Video player") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !library, onClick = onListen, label = { Text("Listen") })
                FilterChip(selected = library, onClick = { onListening(ListeningIntent.ShowPlaylists) }, label = { Text("Playlists") })
            }
            if (library) {
                PlaylistPanel(music.selected, music.playlists, music.currentId, music.importing, onAddSongs,
                    onSong = { index -> onPlayback(MusicIntent.Play(index)); onListen() },
                    onIntent = onPlayback, modifier = Modifier.weight(1f))
            } else {
                if (!inSpace && visual != ListeningScene.GARDEN) preview(Modifier.weight(1f).fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Motion")
                    MotionIntensity.entries.forEach { level ->
                        FilterChip(level == music.intensity, { onPlayback(MusicIntent.SetIntensity(level)) }, { Text(level.name) })
                    }
                }
                SceneChoices(visual, hasXrSession) { onListening(ListeningIntent.ChooseScene(it)) }
                if (music.queue.isEmpty()) {
                    TextButton(onClick = onAddSongs, enabled = !music.importing) { Text("Add music") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (hasXrSession && !panel.fullSpace) TextButton(onClick = onListen) { Text("Enter listening space") }
                    if (inSpace && ready && (visual != ListeningScene.GARDEN || listening.gardens.isNotEmpty())) {
                        TextButton(onClick = { onListening(ListeningIntent.HideControls) }) { Text("Hide controls") }
                    }
                    if (visual != ListeningScene.GARDEN && panel.zoom != 1f) {
                        TextButton(onClick = { onListening(ListeningIntent.Zoom(1f)) }) { Text("Reset zoom") }
                    }
                }
                if (inSpace) Text(
                    if (visual == ListeningScene.GARDEN) "Pinch and drag a terrarium to place it. Pinch the panel background to hide or show controls."
                    else "Pinch the panel background to hide or show controls. Pinch and drag up or down to zoom when hidden.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (panel.spaceUnavailable) Text("Surround rendering is unavailable. The visualizer is playing in the window.")
                if (visual == ListeningScene.GARDEN) {
                    TerrariumControls(listening, onListening, Modifier.weight(1f, fill = false))
                }
            }
            music.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (music.queue.isNotEmpty()) transport()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SceneChoices(selected: ListeningScene, canPlaceObjects: Boolean, onSelect: (ListeningScene) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ListeningScene.entries.filter {
            it != ListeningScene.KALEIDOSCOPE && (canPlaceObjects || it != ListeningScene.GARDEN)
        }.forEach { option ->
            FilterChip(selected = option == selected, onClick = { onSelect(option) }, label = { Text(option.title) })
        }
    }
}
