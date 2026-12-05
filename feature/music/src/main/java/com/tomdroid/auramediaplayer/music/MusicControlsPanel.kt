package com.tomdroid.auramediaplayer.music

import android.view.View
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.scene

@Composable
internal fun MusicControlsPanel(
    session: Session,
    target: Pose,
    ready: (Boolean) -> Unit,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    val source = LocalView.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val pixels = with(density) { IntSize2d(680.dp.roundToPx(), 450.dp.roundToPx()) }
    val composition = rememberCompositionContext()
    val latestContent by rememberUpdatedState(content)
    val onReady by rememberUpdatedState(ready)
    val latestBack by rememberUpdatedState(onBack)
    var entity by remember(session) { mutableStateOf<PanelEntity?>(null) }
    DisposableEffect(session, source, composition, pixels) {
        val view = ComposeView(context).apply {
            setViewTreeLifecycleOwner(source.findViewTreeLifecycleOwner())
            setViewTreeSavedStateRegistryOwner(source.findViewTreeSavedStateRegistryOwner())
            setParentCompositionContext(composition)
            setContent { latestContent() }
        }
        val backCallback = OnBackInvokedCallback { latestBack() }
        var dispatcher: OnBackInvokedDispatcher? = null
        val attachment = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(attached: View) {
                dispatcher = attached.findOnBackInvokedDispatcher()?.also {
                    it.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
                }
            }

            override fun onViewDetachedFromWindow(detached: View) {
                dispatcher?.unregisterOnBackInvokedCallback(backCallback)
                dispatcher = null
            }
        }
        view.addOnAttachStateChangeListener(attachment)
        val panel = runCatching {
            PanelEntity.create(session, view, pixels, "Music controls",
                pose = target, parent = session.scene.activitySpace)
        }.onFailure { android.util.Log.w("MusicSpace", "Could not create music controls", it) }.getOrNull()
        entity = panel
        onReady(panel != null)
        onDispose {
            entity = null
            onReady(false)
            view.removeOnAttachStateChangeListener(attachment)
            dispatcher?.unregisterOnBackInvokedCallback(backCallback)
            runCatching { panel?.parent = null }
            view.disposeComposition()
        }
    }
    SideEffect {
        entity?.let { panel ->
            val size = panel.size
            if (size.width > 0f && size.height > 0f) panel.setScale(minOf(.88f / size.width, .59f / size.height))
            panel.setPose(target, Space.ACTIVITY)
        }
    }
}
