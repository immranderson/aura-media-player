package com.tomdroid.auramediaplayer.cinema

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.tooling.preview.Preview
import com.tomdroid.auramediaplayer.cinema.depth.DepthVideoStatus
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import com.tomdroid.auramediaplayer.playback.StereoLayout
import com.tomdroid.auramediaplayer.playerui.HintIconButton
import com.tomdroid.auramediaplayer.playerui.R as PlayerR
import com.tomdroid.auramediaplayer.playerui.SeekBar
import com.tomdroid.auramediaplayer.playerui.TrackButtons
import com.tomdroid.auramediaplayer.playerui.theme.AuraMediaPlayerTheme
import kotlin.math.roundToInt

internal val CINEMA_BAR_HEIGHT = 272.dp

@Composable
internal fun PlaybackBar(
    following: Boolean,
    onCenter: () -> Unit,
    placementEnabled: Boolean,
    onFollow: () -> Unit,
    onOpen: () -> Unit,
    onTracks: (Int) -> Unit,
    onMore: () -> Unit,
    onHide: () -> Unit,
    showing3d: Boolean,
    onToggleDepth: (() -> Unit)?,
    seekBar: @Composable (Modifier) -> Unit,
    playButton: @Composable () -> Unit,
    skips: @Composable () -> Unit = {},
) {
    Column(Modifier.height(CINEMA_BAR_HEIGHT).fillMaxWidth()) {
        seekBar(Modifier.fillMaxWidth().height(108.dp))
        HorizontalDivider()
        Row(
            Modifier.weight(1.15f).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            playButton()
            skips()
            DepthToggleButton(showing3d, onToggleDepth, Modifier.size(76.dp, 72.dp))
            TrackButtons(onTracks)
        }
        Row(Modifier.fillMaxWidth().height(80.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly) {
            HintIconButton(if (following) "Stop following" else stringResource(R.string.follow),
                R.drawable.ic_follow, onFollow, placementEnabled)
            HintIconButton(stringResource(R.string.center_screen), R.drawable.ic_center, onCenter, placementEnabled)

            HintIconButton(stringResource(PlayerR.string.open_video), R.drawable.ic_file, onOpen)
            HintIconButton(stringResource(R.string.more), R.drawable.ic_more, onMore)
            HintIconButton(stringResource(R.string.hide_controls), R.drawable.ic_hide, onHide)
        }
    }
}

@Preview(name = "Cinema playback toolbar", widthDp = 620, heightDp = 272)
@Composable
internal fun CinemaToolbarPreview() {
    AuraMediaPlayerTheme {
        Surface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 14.dp)) {
                PlaybackBar(
                    following = false, placementEnabled = true,
                    onCenter = {}, onFollow = {}, onOpen = {}, onTracks = {}, onMore = {}, onHide = {},
                    showing3d = false, onToggleDepth = {},
                    seekBar = { SeekBar(2_880_000L, 6_300_000L, seekable = true, clipRevision = 1,
                        seekTo = {}, modifier = it, largeTarget = true) },
                    playButton = { CinemaTransportButton("Pause", true) {} },
                    skips = { CinemaTransportButton("−10 s", true) {}; CinemaTransportButton("+10 s", true) {} },
                )
            }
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
internal fun ScreenOptions(
    screen: CinemaScreenControls,
    onResize: (Float) -> Unit,
    onBend: (Int) -> Unit,
    onBendVertically: (Int) -> Unit,
    onCommit: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        ValueSlider(
            label = R.string.curve,
            displayedValue = if (screen.curve == 0) stringResource(R.string.flat)
            else stringResource(R.string.degrees, screen.curve),
            value = screen.curve.toFloat(),
            range = -MAX_CURVE_DEGREES.toFloat()..MAX_CURVE_DEGREES.toFloat(),
            steps = 0,
            enabled = screen.curveAvailable,
            onChange = { onBend(it.roundToInt()) },
            onFinished = onCommit,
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
            onChange = { onBendVertically(it.roundToInt()) },
            onFinished = onCommit,
            modifier = Modifier.fillMaxWidth(),
        )
        val smaller = stringResource(R.string.smaller)
        val larger = stringResource(R.string.larger)
        val screenWidth = stringResource(R.string.screen_width, screen.widthInMeters)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(screenWidth, Modifier.weight(1f))
            TextButton(
                onClick = { onResize(scaledScreen(screen.scale, 0.8f)); onCommit() },
                enabled = screen.scale > MIN_SCREEN_SCALE,
                modifier = Modifier.semantics {
                    contentDescription = smaller
                    stateDescription = screenWidth
                },
            ) { Text("−") }
            TextButton(
                onClick = { onResize(scaledScreen(screen.scale, 1.25f)); onCommit() },
                modifier = Modifier.semantics {
                    contentDescription = larger
                    stateDescription = screenWidth
                },
            ) { Text("+") }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CinemaPresetOptions(
    screen: CinemaScreenControls,
    state: CinemaPresetState,
    audio: CinemaAudioMode,
    selectedProfile: TheaterProfile?,
    onAudio: (CinemaAudioMode) -> Unit,
    onProfile: (TheaterProfile) -> Unit,
    onSeat: (CinemaSeat) -> Unit,
    onPreset: (CinemaPreset) -> Unit,
    accept: (CinemaPresetIntent) -> Unit,
    depth: CinemaPresetDepth = CinemaConfiguration().presetDepth,
) {
    var naming by remember { mutableStateOf(false) }
    var updating by remember { mutableStateOf<CinemaPreset?>(null) }
    var name by remember { mutableStateOf("") }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Screen presets", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { onProfile(TheaterProfile.THEATER) }, enabled = !screen.pinning) {
                Text(stringResource(R.string.reset_screen))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Audio", style = MaterialTheme.typography.titleSmall)
            CinemaAudioMode.entries.forEach { mode ->
                FilterChip(audio == mode, { onAudio(mode) }, { Text(mode.title) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TheaterProfile.entries.forEach { profile ->
                FilterChip(
                    selected = profile == selectedProfile,
                    onClick = { onProfile(profile) },
                    label = { Text(profile.title) },
                    enabled = !screen.pinning,
                )
            }
        }
        if (state.quickPresets.isNotEmpty()) {
            Text("Quick presets", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (preset in state.quickPresets) {
                    FilterChip(false, { onPreset(preset) }, { Text(preset.name) }, enabled = !screen.pinning)
                }
            }
        }
        TextButton(onClick = { updating = null; name = ""; naming = true }) { Text("Save current setup") }
        if (selectedProfile != null && screen.differsFrom(selectedProfile)) {
            Text(stringResource(R.string.profile_modified), style = MaterialTheme.typography.bodySmall)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SeatRow.entries.forEach { row ->
                FilterChip(screen.seat.row == row, { onSeat(screen.seat.copy(row = row)) }, { Text(row.title) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SeatColumn.entries.forEach { column ->
                FilterChip(screen.seat.column == column, { onSeat(screen.seat.copy(column = column)) }, { Text(column.title) })
            }
        }
        if (state.presets.isNotEmpty()) {
            Text("New videos use ${state.defaultPreset?.name ?: TheaterProfile.THEATER.title}.",
                style = MaterialTheme.typography.bodySmall)
            for (preset in state.presets) {
                SavedPresetRow(preset, state, onPreset, accept, !screen.pinning) {
                    updating = preset
                    name = preset.name
                    naming = true
                }
            }
        }
    }
    if (naming) {
        val editing = updating
        val nameExists = state.presets.any { it.id != editing?.id && it.name.equals(name.trim(), ignoreCase = true) }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text(if (editing == null) "Save screen preset" else "Update screen preset") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Saves screen size, both curves, seat, audio, and 3D settings.")
                    OutlinedTextField(
                        value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true,
                        isError = nameExists,
                        supportingText = if (nameExists) {
                            { Text("A preset with this name already exists") }
                        } else null,
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && !nameExists, onClick = {
                    val shape = CinemaShape(screen.scale, screen.curve, screen.verticalCurve)
                    if (editing == null) {
                        accept(CinemaPresetIntent.Save(CinemaPreset(name, shape, screen.seat, audio, depth = depth)))
                    } else {
                        accept(CinemaPresetIntent.Update(editing.copy(name = name, shape = shape, seat = screen.seat, audio = audio, depth = depth)))
                    }
                    naming = false
                }) { Text(if (editing == null) "Save" else "Update") }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SavedPresetRow(
    preset: CinemaPreset,
    state: CinemaPresetState,
    onPreset: (CinemaPreset) -> Unit,
    accept: (CinemaPresetIntent) -> Unit,
    canApply: Boolean,
    update: () -> Unit,
) {
    val isQuick = preset.id in state.quickIds
    val isDefault = state.defaultId == preset.id
    Column {
        TextButton(onClick = { onPreset(preset) }, enabled = canApply) { Text(preset.name) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(isQuick, { accept(CinemaPresetIntent.ToggleQuick(preset.id)) }, { Text("Quick preset") },
                enabled = isQuick || state.quickIds.size < MAX_QUICK_PRESETS)
            FilterChip(isDefault, { accept(CinemaPresetIntent.SetDefault(preset.id.takeUnless { isDefault })) },
                { Text("Use for new videos") })
            TextButton(onClick = update) { Text("Update") }
            TextButton(onClick = { accept(CinemaPresetIntent.Delete(preset.id)) }) { Text("Delete") }
        }
    }
}

@Composable
internal fun DepthOptions(
    enabled: Boolean,
    strength: Float,
    sourceIsStereo: Boolean,
    status: DepthVideoStatus,
    onEnabled: (Boolean) -> Unit,
    onStrength: (Float) -> Unit,
    onStrengthFinished: () -> Unit,
    showing3d: Boolean,
    onToggleDepth: (() -> Unit)?,
    synthesis: DepthSynthesis,
    onSynthesis: (DepthSynthesis) -> Unit,
    model: DepthModel,
    onModel: (DepthModel) -> Unit,
) {
    Column {
        GestureSwitch(R.string.generated_depth, enabled && !sourceIsStereo, enabled = !sourceIsStereo,
            onChange = onEnabled)
        if (sourceIsStereo) {
            Text(stringResource(R.string.generated_depth_stereo), style = MaterialTheme.typography.bodySmall)
        } else if (enabled) {
            val message = when (status) {
                DepthVideoStatus.STARTING -> R.string.generated_depth_starting
                DepthVideoStatus.UNAVAILABLE -> R.string.generated_depth_unavailable
                else -> null
            }
            message?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.depth_model), style = MaterialTheme.typography.titleSmall)
                for (choice in DepthModel.entries) {
                    val name = stringResource(when (choice) {
                        DepthModel.ZIP_DEPTH -> R.string.depth_zipdepth
                        DepthModel.ZIP_DEPTH_FAST -> R.string.depth_zipdepth_fast
                        DepthModel.MIDAS -> R.string.depth_midas
                    })
                    FilterChip(selected = model == choice, onClick = { onModel(choice) }, label = { Text(name) })
                }
            }
            if (model == DepthModel.ZIP_DEPTH_FAST) {
                Text(stringResource(R.string.depth_fast_hint), style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (choice in DepthSynthesis.entries) {
                    val name = stringResource(if (choice == DepthSynthesis.SMOOTH) R.string.depth_smooth else R.string.depth_edge_aware)
                    FilterChip(selected = synthesis == choice, onClick = { onSynthesis(choice) }, label = { Text(name) })
                }
                if (onToggleDepth != null) DepthToggleButton(showing3d, onToggleDepth)
            }
            ValueSlider(R.string.generated_depth_strength,
                stringResource(R.string.generated_depth_percent, (strength * 100).roundToInt()),
                strength, .1f..1f, steps = 0, onChange = onStrength, onFinished = onStrengthFinished)
        }
    }
}

@Composable
private fun DepthToggleButton(showing3d: Boolean, onToggleDepth: (() -> Unit)?, modifier: Modifier = Modifier) {
    val action = stringResource(when {
        showing3d && onToggleDepth == null -> R.string.depth_native_3d
        showing3d -> R.string.depth_show_2d
        else -> R.string.depth_show_3d
    })
    FilterChip(selected = showing3d, onClick = { onToggleDepth?.invoke() }, enabled = onToggleDepth != null,
        label = { Text(stringResource(R.string.depth_3d), style = MaterialTheme.typography.titleMedium) },
        modifier = modifier.semantics { contentDescription = action })
}
