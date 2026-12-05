package com.tomdroid.auramediaplayer.playerui

import androidx.compose.foundation.AndroidExternalSurface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import java.util.Locale
import kotlin.math.roundToLong

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun WindowPlayer(
    playback: LocalPlayback,
    onOpen: () -> Unit,
    onFullSpace: (() -> Unit)?,
    onMusic: () -> Unit,
    onMacMedia: (() -> Unit)? = null,
    onPhotos: (() -> Unit)? = null,
) {
    var showRecents by remember { mutableStateOf(false) }
    if (showRecents) androidx.compose.ui.window.Dialog(onDismissRequest = { showRecents = false }) {
        Surface(shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.heightIn(max = 460.dp).padding(16.dp)) {
                Text("Recent videos", style = MaterialTheme.typography.titleLarge)
                RecentVideos(playback, onSelected = { showRecents = false }, modifier = Modifier.weight(1f, fill = false))
                TextButton(onClick = { showRecents = false }) { Text("Done") }
            }
        }
    }
    var trackType by remember(playback.openSequence) { mutableStateOf<Int?>(null) }
    trackType?.let { type -> androidx.compose.ui.window.Dialog(onDismissRequest = { trackType = null }) {
        Surface(shape = RoundedCornerShape(16.dp)) { Column(Modifier.heightIn(max = 460.dp).padding(16.dp)) {
            TrackList(playback, type) { trackType = null }
        } }
    } }
    val colors = MaterialTheme.colorScheme
    Surface(modifier = Modifier.fillMaxSize(), color = colors.background) {
        Column(
            modifier = Modifier.safeDrawingPadding().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PlayerHeader(
                title = stringResource(R.string.app_name),
                spaceIcon = if (onFullSpace != null) R.drawable.ic_full_space_switch else null,
                spaceLabel = stringResource(R.string.switch_to_full_space),
                onSwitchSpace = onFullSpace,
                onOpen = onOpen,
                showOpen = playback.title != null,
                actions = {
                    TextButton(onClick = { showRecents = true }) { Text("Recents") }
                    onMacMedia?.let { TextButton(onClick = it) { Text("Mac media") } }
                    onPhotos?.let { TextButton(onClick = it) { Text(stringResource(R.string.open_photos)) } }
                    TextButton(onClick = onMusic) { Text(stringResource(R.string.music)) }
                },
            )
            val shape = RoundedCornerShape(18.dp)
            BoxWithConstraints(
                Modifier.weight(1f).fillMaxWidth().clip(shape)
                    .background(Color(0xFF080808)).border(1.dp, colors.outlineVariant, shape),
                contentAlignment = Alignment.Center,
            ) {
                if (playback.title == null) {
                    EmptyVideo(onOpen)
                } else {
                    val videoWidth = minOf(maxWidth, maxHeight * playback.aspectRatio)
                    AndroidExternalSurface(Modifier.size(videoWidth, videoWidth / playback.aspectRatio)) {
                        onSurface { surface, _, _ ->
                            playback.windowOutput(surface, attached = true)
                            surface.onDestroyed { playback.windowOutput(surface, attached = false) }
                        }
                    }
                    if (playback.cues.isNotEmpty()) {
                        androidx.compose.ui.viewinterop.AndroidView(factory = { androidx.media3.ui.SubtitleView(it) },
                            modifier = Modifier.size(videoWidth, videoWidth / playback.aspectRatio),
                            update = { it.setCues(playback.cues) })
                    }
                    if (playback.buffering) CircularProgressIndicator(Modifier.size(32.dp))
                }
            }
            if (playback.title != null) {
                Surface(shape = RoundedCornerShape(18.dp), color = colors.surface) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { VideoStatus(playback) }
                            TrackButtons { trackType = it }
                        }
                        PlaybackControls(playback)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerHeader(
    title: String,
    spaceIcon: Int?,
    spaceLabel: String,
    onSwitchSpace: (() -> Unit)?,
    onOpen: () -> Unit,
    showOpen: Boolean = true,
    actions: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            title,
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        actions()
        if (showOpen) FilledTonalButton(onClick = onOpen) { Text(stringResource(R.string.open_video)) }
        if (spaceIcon != null && onSwitchSpace != null) {
            IconButton(onClick = onSwitchSpace) {
                Icon(
                    painterResource(spaceIcon),
                    contentDescription = spaceLabel,
                )
            }
        }
    }
}

@Composable
private fun EmptyVideo(onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.padding(18.dp),
    ) {
        Canvas(Modifier.size(62.dp, 42.dp)) {
            val stroke = 1.5.dp.toPx()
            drawRoundRect(
                colors.outline, Offset(stroke, stroke),
                Size(size.width - 2 * stroke, size.height - 2 * stroke),
                CornerRadius(8.dp.toPx()), style = Stroke(stroke),
            )
            val triangle = Path().apply {
                moveTo(size.width * 0.43f, size.height * 0.30f)
                lineTo(size.width * 0.64f, size.height * 0.50f)
                lineTo(size.width * 0.43f, size.height * 0.70f)
                close()
            }
            drawPath(triangle, colors.primary)
        }
        Text(
            stringResource(R.string.empty_video),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onOpen, modifier = Modifier.widthIn(min = 172.dp).heightIn(min = 60.dp)) {
            Text(stringResource(R.string.open_video), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun VideoStatus(playback: LocalPlayback) {
    val title = playback.title ?: return
    Text(
        title,
        style = MaterialTheme.typography.titleMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    playback.error?.let {
        Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    if (playback.error == null && playback.audioUnavailable) {
        Text(stringResource(R.string.error_audio_codec), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun SeekBar(playback: LocalPlayback, modifier: Modifier = Modifier, largeTarget: Boolean = false) {
    val duration = playback.duration
    val seekLabel = stringResource(R.string.seek_video)
    var seekFraction by remember(playback.openSequence) { mutableStateOf<Float?>(null) }
    val elapsed = seekFraction?.let { (it * duration).roundToLong() } ?: playback.position
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(formatTime(elapsed), style = MaterialTheme.typography.labelMedium)
        Slider(
            value = seekFraction ?: if (duration > 0) (elapsed.toFloat() / duration).coerceIn(0f, 1f) else 0f,
            onValueChange = { seekFraction = it },
            onValueChangeFinished = {
                seekFraction?.let { playback.seekTo((it * duration).roundToLong()) }
                seekFraction = null
            },
            enabled = playback.seekable && duration > 0,
            modifier = Modifier.weight(1f).then(if (largeTarget) Modifier.height(80.dp) else Modifier)
                .semantics { contentDescription = seekLabel },
        )
        Text(formatTime(duration), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun PlaybackButton(playback: LocalPlayback) {
    val playLabel = when {
        playback.ended -> R.string.replay
        playback.wantsToPlay -> R.string.pause
        else -> R.string.play
    }
    Button(onClick = playback::togglePlayback, enabled = playback.error == null) {
        Text(stringResource(playLabel))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaybackControls(playback: LocalPlayback) {
    SeekBar(playback)
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    FlowRow(
        modifier = Modifier.padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PlaybackButton(playback)
        OutlinedButton(onClick = { playback.seekTo(playback.position - 10_000) }, enabled = playback.seekable) {
            Text(stringResource(R.string.back_ten))
        }
        OutlinedButton(onClick = { playback.seekTo(playback.position + 10_000) }, enabled = playback.seekable) {
            Text(stringResource(R.string.forward_ten))
        }
        if (playback.buffering) {
            Spacer(Modifier.width(4.dp))
            Box(Modifier.height(48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }
    }
}

private fun formatTime(millis: Long): String {
    val seconds = millis / 1000
    val hours = seconds / 3600
    val minutes = seconds / 60 % 60
    val remainder = seconds % 60
    return if (hours > 0) {
        String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, remainder)
    } else {
        String.format(Locale.getDefault(), "%d:%02d", minutes, remainder)
    }
}
