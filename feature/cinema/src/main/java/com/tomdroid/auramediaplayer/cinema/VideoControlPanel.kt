package com.tomdroid.auramediaplayer.cinema

import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.xr.runtime.math.IntSize2d

@Composable
internal fun VideoControlPanel(
    screen: SpatialScreen,
    width: Dp,
    height: Dp,
    expanded: Boolean,
    onReady: (Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    val source = LocalView.current
    val context = LocalContext.current
    val composition = rememberCompositionContext()
    val latestContent by rememberUpdatedState(content)
    val reportReady by rememberUpdatedState(onReady)
    val density = LocalDensity.current
    val pixels = with(density) { IntSize2d(width.roundToPx(), height.roundToPx()) }
    DisposableEffect(screen, source, composition) {
        val view = ComposeView(context).apply {
            id = View.generateViewId()
            setViewTreeLifecycleOwner(source.findViewTreeLifecycleOwner())
            setViewTreeSavedStateRegistryOwner(source.findViewTreeSavedStateRegistryOwner())
            setParentCompositionContext(composition)
            setContent {
                if (screen.controlsVisible) latestContent()
            }
        }
        val overlay = object : FrameLayout(context) {
            override fun dispatchHoverEvent(event: MotionEvent): Boolean {
                if (!screen.controlsInteractive) return false
                screen.hoverControls(event.actionMasked != MotionEvent.ACTION_HOVER_EXIT)
                return super.dispatchHoverEvent(event)
            }

            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (!screen.controlsInteractive && event.actionMasked != MotionEvent.ACTION_CANCEL) return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> screen.onControlTouch(true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> screen.onControlTouch(false)
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply { addView(view) }
        val created = runCatching { screen.attachControls(overlay, pixels) }
            .onFailure { Log.w("AuraScreen", "Could not create spatial controls", it) }.getOrNull()
        reportReady(created != null)
        onDispose {
            if (created != null) screen.detachControls(created)
            view.disposeComposition()
        }
    }
    SideEffect { screen.sizeControls(pixels, expanded) }
}
