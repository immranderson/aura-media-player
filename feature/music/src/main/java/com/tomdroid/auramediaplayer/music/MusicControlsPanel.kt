package com.tomdroid.auramediaplayer.music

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
internal fun MusicControlsPanel(session: Session, target: Pose?, ready: (Boolean) -> Unit, content: @Composable () -> Unit) {
    val source = LocalView.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val pixels = with(density) { IntSize2d(680.dp.roundToPx(), 450.dp.roundToPx()) }
    val composition = rememberCompositionContext()
    val latestContent by rememberUpdatedState(content)
    val onReady by rememberUpdatedState(ready)
    var entity by remember(session) { mutableStateOf<PanelEntity?>(null) }
    DisposableEffect(session, source, composition, pixels) {
        val view = ComposeView(context).apply {
            setViewTreeLifecycleOwner(source.findViewTreeLifecycleOwner())
            setViewTreeSavedStateRegistryOwner(source.findViewTreeSavedStateRegistryOwner())
            setParentCompositionContext(composition)
            setContent { latestContent() }
        }
        val panel = runCatching {
            PanelEntity.create(session, view, pixels, "Music controls",
                pose = target ?: session.scene.mainPanelEntity.getPose(Space.ACTIVITY), parent = session.scene.activitySpace)
        }.onFailure { android.util.Log.w("MusicSpace", "Could not create music controls", it) }.getOrNull()
        entity = panel
        onReady(panel != null)
        onDispose {
            entity = null
            onReady(false)
            runCatching { panel?.parent = null }
            view.disposeComposition()
        }
    }
    SideEffect {
        entity?.let { panel ->
            val size = panel.size
            if (size.width > 0f && size.height > 0f) panel.setScale(minOf(.88f / size.width, .59f / size.height))
            target?.let { panel.setPose(it, Space.ACTIVITY) }
        }
    }
}
