package com.tomdroid.auramediaplayer.playerui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.ui.DefaultTrackNameProvider
import com.tomdroid.auramediaplayer.playback.LocalPlayback

@Composable
fun TrackButtons(onChoose: (Int) -> Unit) {
    IconButton(onClick = { onChoose(C.TRACK_TYPE_AUDIO) }) {
        Icon(painterResource(R.drawable.ic_audio_tracks), stringResource(R.string.audio_tracks))
    }
    IconButton(onClick = { onChoose(C.TRACK_TYPE_TEXT) }) {
        Icon(painterResource(R.drawable.ic_subtitle_tracks), stringResource(R.string.subtitle_tracks))
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun TrackList(playback: LocalPlayback, type: Int, onDone: () -> Unit) {
    val audio = type == C.TRACK_TYPE_AUDIO
    val groups = playback.tracks.groups.filter { it.type == type }
    val resources = LocalResources.current
    val names = remember(resources) { DefaultTrackNameProvider(resources) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(if (audio) R.string.audio_tracks else R.string.subtitle_tracks), Modifier.weight(1f))
        TextButton(onClick = onDone) { Text(stringResource(R.string.done)) }
    }
    HorizontalDivider()
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (groups.isEmpty()) Text(stringResource(R.string.no_tracks), Modifier.padding(vertical = 12.dp))
        else {
            val automatic = if (audio) groups.none { playback.hasTrackOverride(it) }
                else groups.none { it.isSelected }
            FilterChip(selected = automatic, onClick = { playback.selectTrack(type, null); onDone() },
                label = { Text(stringResource(if (audio) R.string.audio_auto else R.string.subtitles_off)) })
            var ordinal = 0
            for (group in groups) for (index in 0 until group.length) {
                ordinal++
                val format = group.getTrackFormat(index)
                val description = listOfNotNull(format.label, names.getTrackName(format)).distinct().joinToString(" · ")
                FilterChip(selected = group.isTrackSelected(index), enabled = group.isTrackSupported(index),
                    onClick = { playback.selectTrack(type, group, index); onDone() },
                    label = { Text("$ordinal  $description") })
            }
        }
    }
}
