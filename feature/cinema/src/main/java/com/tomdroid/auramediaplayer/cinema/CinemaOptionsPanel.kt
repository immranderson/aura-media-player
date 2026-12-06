package com.tomdroid.auramediaplayer.cinema

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.tomdroid.auramediaplayer.playerui.R as PlayerR
import com.tomdroid.auramediaplayer.playerui.theme.AuraMediaPlayerTheme
import kotlin.math.roundToInt

internal data class CinemaScreenControls(
    val shape: CinemaShape,
    val seat: CinemaSeat,
    val widthInMeters: Float,
    val pinning: Boolean,
    val curveAvailable: Boolean,
) {
    val scale get() = shape.scale
    val curve get() = shape.horizontal
    val verticalCurve get() = shape.vertical

    fun differsFrom(profile: TheaterProfile): Boolean {
        val standard = profile.shape(widthInMeters / scale)
        return kotlin.math.abs(standard.scale - scale) > .001f || standard.horizontal != curve ||
            standard.vertical != verticalCurve || profile.seat != seat
    }
}

internal fun SpatialScreen.controls() = CinemaScreenControls(
    CinemaShape(scale, curve, verticalCurve), seat, widthInMeters, pinning, curveAvailable,
)

@Composable
internal fun CinemaOptionsPanel(
    panel: CinemaPanel,
    pinning: Boolean,
    pinned: Boolean,
    onPanel: (CinemaPanel) -> Unit,
    onPin: () -> Unit,
    onClear: () -> Unit,
    onMusic: () -> Unit,
    onHide: () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (panel == CinemaPanel.Preferences) {
                TextButton(onClick = { onPanel(CinemaPanel.Options) }) { Text(stringResource(R.string.back_to_controls)) }
            } else {
                val pinLabel = when {
                    pinning -> R.string.pinning
                    pinned -> R.string.unpin
                    else -> R.string.pin_short
                }
                TextButton(onClick = onPin, enabled = !pinning) { Text(stringResource(pinLabel)) }
                TextButton(onClick = onClear) { Text(stringResource(R.string.clear_view)) }
                TextButton(onClick = onMusic) { Text(stringResource(PlayerR.string.music)) }
                TextButton(onClick = { onPanel(CinemaPanel.Recents) }) { Text("Recents") }
                TextButton(onClick = { onPanel(CinemaPanel.Preferences) }) { Text(stringResource(R.string.preferences)) }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onHide) { Text(stringResource(R.string.hide_controls)) }
        }
        HorizontalDivider()
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { content() }
    }
}

@Composable
internal fun CinemaPreferencesContent(
    pinchOnly: Boolean,
    palmEnabled: Boolean,
    holdMillis: Int,
    onHoldChange: (Int) -> Unit,
    onPalmChange: (Boolean) -> Unit,
    onSetting: (CinemaSetting) -> Unit,
    onHomeSpace: () -> Unit,
) {
    Text(stringResource(R.string.overlay_trigger))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (pinch in listOf(false, true)) {
            FilterChip(
                selected = pinchOnly == pinch,
                onClick = { onSetting(CinemaSetting.OverlayOnPinch(pinch)) },
                label = { Text(stringResource(if (pinch) R.string.hand_pinch else R.string.hand_detected)) },
            )
        }
    }
    GestureSwitch(R.string.palm_shortcut, palmEnabled, onChange = onPalmChange)
    if (palmEnabled) {
        ValueSlider(
            R.string.palm_hold, stringResource(R.string.hold_seconds, holdMillis / 1000f),
            holdMillis.toFloat(), 500f..3000f, steps = 9,
            onChange = { onHoldChange(it.roundToInt()) },
            onFinished = { onSetting(CinemaSetting.PalmHold(holdMillis)) },
        )
        Hint(R.string.palm_hint)
    }
    TextButton(onClick = onHomeSpace) { Text(stringResource(R.string.switch_to_home_space)) }
}

@Preview(name = "Cinema preferences", widthDp = 620, heightDp = 345)
@Composable
internal fun CinemaPreferencesPreview() = CinemaPanelPreview(CinemaPanel.Preferences) {
    CinemaPreferencesContent(
        pinchOnly = true, palmEnabled = true, holdMillis = 1250,
        onHoldChange = {}, onPalmChange = {}, onSetting = {}, onHomeSpace = {},
    )
}

@Preview(name = "Cinema screen presets", widthDp = 620, heightDp = 470)
@Composable
internal fun CinemaPresetsPreview() = CinemaPanelPreview(CinemaPanel.Options) {
    val profile = TheaterProfile.THEATER
    val screen = CinemaScreenControls(profile.shape(3.2f), profile.seat, 3.2f, pinning = false, curveAvailable = true)
    CinemaPresetOptions(
        screen, CinemaPresetState(emptyList()), CinemaAudioMode.DEVICE, profile,
        onAudio = {}, onProfile = {}, onSeat = {}, onPreset = {}, accept = {},
    )
    ScreenOptions(screen, onResize = {}, onBend = {}, onBendVertically = {}, onCommit = {})
}

@Composable
private fun CinemaPanelPreview(panel: CinemaPanel, content: @Composable () -> Unit) {
    AuraMediaPlayerTheme {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.padding(horizontal = 14.dp)) {
                CinemaOptionsPanel(panel, pinning = false, pinned = false, onPanel = {}, onPin = {},
                    onClear = {}, onMusic = {}, onHide = {}, content = content)
            }
        }
    }
}
