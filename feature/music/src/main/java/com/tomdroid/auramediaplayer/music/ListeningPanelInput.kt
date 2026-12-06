package com.tomdroid.auramediaplayer.music

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import kotlin.math.abs

@Composable
internal fun HiddenListeningControls(zoom: Float, onZoom: (Float) -> Unit, onToggle: () -> Unit) {
    Box(Modifier.fillMaxSize()
        .semantics {
            contentDescription = "Show listening controls"
            onClick {
                onToggle()
                true
            }
        }
        .listeningPanelGesture(zoom, onZoom, onToggle))
}

@Composable
internal fun Modifier.listeningPanelGesture(
    zoom: Float = 1f,
    onZoom: ((Float) -> Unit)? = null,
    onToggle: () -> Unit,
): Modifier {
    val initialZoom by rememberUpdatedState(zoom)
    val updateZoom by rememberUpdatedState(onZoom)
    val toggle by rememberUpdatedState(onToggle)
    return pointerInput(Unit) {
        awaitEachGesture {
            // Main-pass input reaches buttons, lists, and the scrubber before their parent.
            val down = awaitFirstDown(requireUnconsumed = true)
            val gesture = ListeningGesture(initialZoom)
            while (true) {
                val event = awaitPointerEvent()
                if (event.changes.any { it.id != down.id && it.pressed }) break
                val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                if (pointer.isConsumed) break
                if (!pointer.pressed) {
                    if (gesture.isTap) {
                        pointer.consume()
                        toggle()
                    }
                    break
                }
                val delta = pointer.position - down.position
                val slop = maxOf(viewConfiguration.touchSlop, size.height * .045f)
                val vertical = if (delta.y > 0) (delta.y - slop).coerceAtLeast(0f)
                    else (delta.y + slop).coerceAtMost(0f)
                val adjusted = gesture.move(-vertical / size.height.coerceAtLeast(1), delta.getDistance() > slop)
                if (!gesture.isTap) updateZoom?.let {
                    it(adjusted)
                    pointer.consume()
                }
            }
        }
    }
}

internal fun musicPanelInFrontOf(head: Pose): Pose {
    val forward = head.forward
    val up = if (abs(forward dot Vector3.Up) > .995f) head.up else Vector3.Up
    return Pose(head.translation + forward * 1.45f, Quaternion.fromLookTowards(-forward, up))
}
