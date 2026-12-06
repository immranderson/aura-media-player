package com.tomdroid.auramediaplayer.music

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale

@Composable
internal fun MusicTransport(state: MusicState, elapsed: Long, onIntent: (MusicIntent) -> Unit) {
    val songs = state.queue
    val index = songs.indexOfFirst { it.id == state.currentId }.coerceAtLeast(0)
    var scrubbing by remember(state.currentId, state.seekRevision) { mutableStateOf<Float?>(null) }
    HorizontalDivider()
    Text(songs.getOrNull(index)?.name.orEmpty(), modifier = Modifier.padding(top = 8.dp),
        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    val duration = state.duration
    val fraction = scrubbing ?: if (duration > 0) (elapsed.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(timestamp(if (scrubbing != null) (duration * fraction).toLong() else elapsed))
        Slider(value = fraction, onValueChange = { scrubbing = it }, enabled = duration > 0,
            modifier = Modifier.weight(1f), onValueChangeFinished = {
                onIntent(MusicIntent.Seek((duration * fraction).toLong()))
                scrubbing = null
            })
        Text(timestamp(duration))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onIntent(MusicIntent.Previous) }) { Text("Previous") }
        FilledTonalButton(onClick = { onIntent(MusicIntent.Toggle) }) { Text(if (state.wantsPlayback) "Pause" else "Play") }
        TextButton(onClick = { onIntent(MusicIntent.Next) }, enabled = index < songs.lastIndex) { Text("Next") }
    }
}

private fun timestamp(ms: Long): String = String.format(Locale.ROOT, "%d:%02d", ms / 60000, ms / 1000 % 60)
