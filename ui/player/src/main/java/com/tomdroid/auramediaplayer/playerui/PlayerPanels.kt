package com.tomdroid.auramediaplayer.playerui

import androidx.compose.foundation.AndroidExternalSurface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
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
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import java.util.Locale
import com.tomdroid.auramediaplayer.playerui.theme.AuraMediaPlayerTheme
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
    WindowPlayerContent(
        hasVideo = playback.title != null,
        onOpen = onOpen,
        onFullSpace = onFullSpace,
        onMusic = onMusic,
        onMacMedia = onMacMedia,
        onPhotos = onPhotos,
        onRecents = { showRecents = true },
        series = { OpenSeriesFolder(playback) },
        picture = {
            val videoWidth = minOf(maxWidth, maxHeight * playback.aspectRatio)
            AndroidExternalSurface(Modifier.size(videoWidth, videoWidth / playback.aspectRatio)) {
                onSurface { surface, _, _ ->
                    playback.windowOutput(surface, attached = true)
                    surface.onDestroyed { playback.windowOutput(surface, attached = false) }
                }
            }
            if (playback.cues.isNotEmpty()) {
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { androidx.media3.ui.SubtitleView(it) },
                    modifier = Modifier.size(videoWidth, videoWidth / playback.aspectRatio),
                    update = { it.applyCaptionStyle(playback.captionStyle); it.setCues(playback.cues) },
                )
            }
            if (playback.buffering) CircularProgressIndicator(Modifier.size(32.dp))
        },
        transport = {
            Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { VideoStatus(playback) }
                        TrackButtons { trackType = it }
                    }
                    PlaybackControls(playback)
                    UpcomingEpisode(playback)
                }
            }
        },
    )
}

@Composable
private fun WindowPlayerContent(
    hasVideo: Boolean,
    onOpen: () -> Unit,
    onFullSpace: (() -> Unit)?,
    onMusic: () -> Unit,
    onMacMedia: (() -> Unit)?,
    onPhotos: (() -> Unit)?,
    onRecents: () -> Unit,
    series: @Composable () -> Unit = {},
    picture: @Composable BoxWithConstraintsScope.() -> Unit,
    transport: @Composable () -> Unit,
) {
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
                showOpen = hasVideo,
                actions = {
                    series()
                    TextButton(onClick = onRecents) { Text("Recents") }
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
                if (hasVideo) picture() else EmptyVideo(onOpen)
            }
            if (hasVideo) transport()
        }
    }
}

@Preview(name = "Video library", widthDp = 800, heightDp = 460)
@Composable
internal fun WindowPlayerPreview() {
    AuraMediaPlayerTheme {
        WindowPlayerContent(
            hasVideo = false, onOpen = {}, onFullSpace = null,
            onMusic = {}, onMacMedia = {}, onPhotos = {}, onRecents = {},
            picture = {}, transport = {},
        )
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
    SeekBar(playback.position, playback.duration, playback.seekable, playback.openSequence, playback::seekTo, modifier, largeTarget)
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun SeekBar(
    position: Long,
    duration: Long,
    seekable: Boolean,
    clipRevision: Int,
    seekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
    largeTarget: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovering by interaction.collectIsHoveredAsState()
    val seekLabel = stringResource(R.string.seek_video)
    var seekFraction by remember(clipRevision) { mutableStateOf<Float?>(null) }
    val currentSeek by rememberUpdatedState(seekTo)
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val xrSeek = if (largeTarget && seekable && duration > 0) Modifier.pointerInput(clipRevision, duration, layoutDirection) {
        try {
            awaitEachGesture {
                val down = awaitFirstDown(pass = PointerEventPass.Initial)
                down.consume()
                val inset = 24.dp.toPx()
                fun fraction(x: Float): Float {
                    val value = ((x - inset) / (size.width - inset * 2).coerceAtLeast(1f)).coerceIn(0f, 1f)
                    return if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) 1f - value else value
                }
                var selected = fraction(down.position.x)
                seekFraction = selected
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed) break
                    change.consume()
                    if (!change.pressed) {
                        currentSeek((selected * duration).roundToLong())
                        break
                    }
                    selected = fraction(change.position.x)
                    seekFraction = selected
                }
                seekFraction = null
            }
        } finally { seekFraction = null }
    } else Modifier
    val elapsed = seekFraction?.let { (it * duration).roundToLong() } ?: position
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val timeStyle = if (largeTarget) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium
        Text(formatTime(elapsed), style = timeStyle)
        Slider(
            value = seekFraction ?: if (duration > 0) (elapsed.toFloat() / duration).coerceIn(0f, 1f) else 0f,
            onValueChange = { seekFraction = it },
            onValueChangeFinished = {
                seekFraction?.let { seekTo((it * duration).roundToLong()) }
                seekFraction = null
            },
            enabled = seekable && duration > 0,
            interactionSource = interaction,
            thumb = {
                if (largeTarget) {
                    androidx.compose.material3.SliderDefaults.Thumb(interaction, enabled = seekable && duration > 0,
                        thumbSize = androidx.compose.ui.unit.DpSize(28.dp, 48.dp))
                } else androidx.compose.material3.SliderDefaults.Thumb(interaction, enabled = seekable && duration > 0)
            },
            modifier = Modifier.weight(1f).then(if (largeTarget) Modifier.height(108.dp).then(xrSeek).hoverable(interaction)
                .background(if (hovering) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(12.dp)).padding(horizontal = 10.dp) else Modifier)
                .semantics { contentDescription = seekLabel },
        )
        Text(formatTime(duration), style = timeStyle)
    }
}

@Composable
fun PlaybackButton(playback: LocalPlayback) {
    PlaybackButton(playback.ended, playback.wantsToPlay, playback.error == null, playback::togglePlayback)
}

@Composable
fun PlaybackButton(ended: Boolean, wantsToPlay: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val playLabel = when {
        ended -> R.string.replay
        wantsToPlay -> R.string.pause
        else -> R.string.play
    }
    Button(onClick = onToggle, enabled = enabled) {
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
