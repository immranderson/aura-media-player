package com.tomdroid.auramediaplayer.playerui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import kotlinx.coroutines.delay

@Composable
fun NextEpisodePrompt(playback: LocalPlayback) {
    val next = playback.nextEpisode ?: return
    if (playback.nextDismissed || playback.duration <= 0 || playback.duration - playback.position > 20000) return
    if (!playback.ended) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var countdown by remember(playback.openSequence) { mutableIntStateOf(8) }
    LaunchedEffect(playback.ended, lifecycle, next) {
        if (playback.ended) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (countdown > 0) { delay(1000); countdown-- }
            playback.playNext()
        }
    }
    AlertDialog(onDismissRequest = { playback.dismissNext(false) },
        title = { Text("Up next") }, text = { Text(next.title + if (playback.ended) " · ${countdown}s" else "") },
        confirmButton = { TextButton(onClick = playback::playNext) { Text("Play now") } },
        dismissButton = { androidx.compose.foundation.layout.Row {
            TextButton(onClick = { playback.dismissNext(false) }) { Text("Cancel") }
            TextButton(onClick = { playback.dismissNext(true) }) { Text("Stop after this episode") }
        } })
}

@Composable
fun UpcomingEpisode(playback: LocalPlayback) {
    val next = playback.nextEpisode ?: return
    if ((playback.ended && !playback.nextDismissed) || playback.duration <= 0 || playback.duration - playback.position > 20000) return
    androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text("Up next · ${next.title}", androidx.compose.ui.Modifier.weight(1f), maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        TextButton(onClick = playback::playNext) { Text("Play now") }
        TextButton(onClick = { playback.dismissNext(true) }) { Text("Stop here") }
    }
}
