package com.tomdroid.auramediaplayer.cinema

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import com.tomdroid.auramediaplayer.playback.StereoLayout
import com.tomdroid.auramediaplayer.playerui.PlaybackButton
import com.tomdroid.auramediaplayer.playerui.R as PlayerR
import com.tomdroid.auramediaplayer.playerui.SeekBar
import com.tomdroid.auramediaplayer.playerui.TrackButtons
import kotlin.math.roundToInt

@Composable
internal fun PlaybackBar(
    playback: LocalPlayback,
    following: Boolean,
    onCenter: () -> Unit,
    placementEnabled: Boolean,
    onFollow: () -> Unit,
    onOpen: () -> Unit,
    onTracks: (Int) -> Unit,
    onMore: () -> Unit,
    onHide: () -> Unit,
) {
    Column(Modifier.height(130.dp).fillMaxWidth()) {
        SeekBar(playback, Modifier.fillMaxWidth().height(80.dp), largeTarget = true)
        HorizontalDivider()
        Row(
            Modifier.weight(1.15f).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PlaybackButton(playback)
            FilterChip(
                selected = following,
                enabled = placementEnabled,
                onClick = onFollow,
                label = { Text(stringResource(R.string.follow)) },
            )
            TextButton(onClick = onCenter, enabled = placementEnabled) { Text(stringResource(R.string.center_screen)) }
            Spacer(Modifier.weight(1f))
            TrackButtons(onTracks)
            TextButton(onClick = onOpen) { Text(stringResource(PlayerR.string.open_video)) }
            TextButton(onClick = onMore) { Text(stringResource(R.string.more)) }
            TextButton(onClick = onHide) { Text(stringResource(R.string.hide_controls)) }
        }
    }
}

private val StereoLayout.label: Int get() = when (this) {
    StereoLayout.AUTO -> R.string.stereo_auto
    StereoLayout.MONO -> R.string.stereo_mono
    StereoLayout.HALF_SBS -> R.string.stereo_half
    StereoLayout.FULL_SBS -> R.string.stereo_full
}

@Composable
internal fun StereoOptions(playback: LocalPlayback) {
    Column {
        Text(stringResource(R.string.stereo_title))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (choice in StereoLayout.entries) {
                FilterChip(
                    selected = playback.stereoChoice == choice,
                    onClick = { playback.chooseStereo(choice) },
                    label = {
                        Text(if (choice == StereoLayout.AUTO) stringResource(R.string.stereo_detected,
                            stringResource(playback.detectedStereo.label)) else stringResource(choice.label))
                    },
                )
            }
        }
    }
}

@Composable
internal fun ScreenOptions(screen: SpatialScreen) {
    Column(Modifier.fillMaxWidth()) {
        ValueSlider(
            label = R.string.curve,
            displayedValue = if (screen.curve == 0) stringResource(R.string.flat)
            else stringResource(R.string.degrees, screen.curve),
            value = screen.curve.toFloat(),
            range = -MAX_CURVE_DEGREES.toFloat()..MAX_CURVE_DEGREES.toFloat(),
            steps = 0,
            enabled = screen.curveAvailable,
            onChange = { screen.bend(it.roundToInt()) },
            modifier = Modifier.fillMaxWidth(),
        )
        ValueSlider(
            label = R.string.vertical_curve,
            displayedValue = if (screen.verticalCurve == 0) stringResource(R.string.flat)
            else stringResource(R.string.degrees, screen.verticalCurve),
            value = screen.verticalCurve.toFloat(),
            range = -MAX_VERTICAL_CURVE.toFloat()..MAX_VERTICAL_CURVE.toFloat(),
            steps = 0,
            enabled = screen.curveAvailable,
            onChange = { screen.bendVertically(it.roundToInt()) },
            modifier = Modifier.fillMaxWidth(),
        )
        val smaller = stringResource(R.string.smaller)
        val larger = stringResource(R.string.larger)
        val screenWidth = stringResource(R.string.screen_width, screen.widthInMeters)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(screenWidth, Modifier.weight(1f))
            TextButton(
                onClick = { screen.resize(scaledScreen(screen.scale, 0.8f)) },
                enabled = screen.scale > MIN_SCREEN_SCALE,
                modifier = Modifier.semantics {
                    contentDescription = smaller
                    stateDescription = screenWidth
                },
            ) { Text("−") }
            TextButton(
                onClick = { screen.resize(scaledScreen(screen.scale, 1.25f)) },
                modifier = Modifier.semantics {
                    contentDescription = larger
                    stateDescription = screenWidth
                },
            ) { Text("+") }
            TextButton(onClick = screen::reset, enabled = !screen.pinning) {
                Text(stringResource(R.string.reset_screen))
            }
        }
    }
}

@Composable
internal fun ValueSlider(
    label: Int,
    displayedValue: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean = true,
    onChange: (Float) -> Unit,
    onFinished: (() -> Unit)? = null,
    modifier: Modifier = Modifier.fillMaxWidth(),
) {
    val name = stringResource(label)
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(name)
        Slider(
            value = value,
            onValueChange = onChange,
            onValueChangeFinished = onFinished,
            modifier = Modifier.weight(1f).semantics { contentDescription = name },
            enabled = enabled,
            valueRange = range,
            steps = steps,
        )
        Text(displayedValue)
    }
}

@Composable
internal fun GestureSwitch(label: Int, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val name = stringResource(label)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f))
        Switch(checked, onChange, enabled = enabled, modifier = Modifier.semantics { contentDescription = name })
    }
}

@Composable
internal fun Hint(message: Int) {
    Text(
        stringResource(message),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}
