package com.tomdroid.auramediaplayer.playerui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.sp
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
    HintIconButton(stringResource(R.string.audio_tracks), R.drawable.ic_audio_tracks, { onChoose(C.TRACK_TYPE_AUDIO) })
    HintIconButton(stringResource(R.string.subtitle_tracks), R.drawable.ic_subtitle_tracks, { onChoose(C.TRACK_TYPE_TEXT) })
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
        if (audio) FilterChip(selected = playback.nightListening, onClick = playback::toggleNightListening,
            label = { Text("Night listening · " + if (playback.nightListening) "On" else "Off") })
        else CaptionSettings(playback)
        val alternate = groups.firstNotNullOfOrNull { group ->
            (0 until group.length).firstOrNull { group.isTrackSupported(it) && !group.isTrackSelected(it) }
                ?.let { group to it }
        }
        if (groups.isNotEmpty() && groups.none { it.isSelected }) Text(if (audio) "No audio track is selected." else "Subtitles are off.")
        if (alternate != null && (audio || playback.error != null)) {
            val (group, index) = alternate
            TextButton(onClick = { playback.selectTrack(type, group, index) }) {
                Text("Try " + names.getTrackName(group.getTrackFormat(index)))
            }
        }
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
                    label = { Text(listOfNotNull("$ordinal  $description", format.sampleMimeType,
                        when (group.getTrackSupport(index)) {
                            C.FORMAT_HANDLED -> if (group.isTrackSelected(index)) "Selected" else "Available"
                            C.FORMAT_UNSUPPORTED_DRM -> "Unsupported DRM"
                            C.FORMAT_EXCEEDS_CAPABILITIES -> "Exceeds decoder capabilities"
                            else -> "Unsupported format"
                        }).joinToString(" · ")) })
            }
        }
    }
}

@Composable
private fun CaptionSettings(playback: LocalPlayback) {
    val style = playback.captionStyle
    androidx.compose.foundation.layout.Box(
        Modifier.fillMaxWidth().height(96.dp).background(androidx.compose.ui.graphics.Color.DarkGray)
    ) {
        Text("Sample subtitle", Modifier.align(Alignment.BottomCenter).padding(bottom = (96 * style.bottom).dp)
            .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = style.opacity)),
            color = androidx.compose.ui.graphics.Color.White, fontSize = (320 * style.size).sp)
    }
    Text("Text size")
    androidx.compose.material3.Slider(style.size, { playback.styleCaptions(style.copy(size = it)) }, valueRange = .035f.. .09f)
    Text("Background opacity")
    androidx.compose.material3.Slider(style.opacity, { playback.styleCaptions(style.copy(opacity = it)) })
    Text("Height above bottom")
    androidx.compose.material3.Slider(style.bottom, { playback.styleCaptions(style.copy(bottom = it)) }, valueRange = .02f.. .4f)
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { playback.shiftSubtitles(-100) }) { Text("Earlier") }
        Text("${playback.subtitleDelay} ms")
        TextButton(onClick = { playback.shiftSubtitles(100) }) { Text("Later") }
    }
}
