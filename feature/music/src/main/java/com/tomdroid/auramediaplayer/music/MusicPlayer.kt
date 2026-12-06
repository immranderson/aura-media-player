package com.tomdroid.auramediaplayer.music

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.runtime.Session

@Composable
fun MusicPlayer(
    session: Session?,
    onVideo: () -> Unit,
    onMacMedia: (() -> Unit)? = null,
    sharedTrack: SharedMusicTrack? = null,
    onSharedTrackOpened: () -> Unit = {},
) {
    val music: MusicViewModel = viewModel()
    val listening: ListeningSpaceViewModel = viewModel()
    val musicState by music.state.collectAsStateWithLifecycle()
    val listeningState by listening.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = LocalViewModelStoreOwner.current as? Activity
    val capabilities = LocalSpatialCapabilities.current
    val space = ListeningCapabilities(session != null, capabilities.isContent3dEnabled, capabilities.isSpatialUiEnabled)
    val visual = listeningState.scene.takeUnless { session == null && it == ListeningScene.GARDEN }
        ?: ListeningScene.RESONANCE

    DisposableEffect(lifecycle, activity, music, listening) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) music.accept(MusicIntent.Pause)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            music.accept(MusicIntent.Pause)
            if (activity?.isChangingConfigurations != true) listening.accept(ListeningIntent.Detach)
        }
    }
    val view = LocalView.current
    DisposableEffect(musicState.playing, view) {
        val previous = view.keepScreenOn
        if (musicState.playing) view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }

    var importTarget by rememberSaveable { mutableStateOf(musicState.selectedId) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        music.accept(MusicIntent.AddSongs(importTarget, uris))
    }
    LaunchedEffect(session) {
        listening.restoreRoom()
        listening.accept(ListeningIntent.Attach(musicState.selected.songs.isNotEmpty() || sharedTrack != null, space))
    }
    LaunchedEffect(sharedTrack) {
        if (sharedTrack != null) {
            listening.accept(ListeningIntent.OpenSharedTrack)
            music.accept(MusicIntent.PlayShared(sharedTrack))
            onSharedTrackOpened()
        }
    }

    ListeningSpaceHost(session, music, listening, listeningState, visual, onVideo) { inSpace, ready ->
        MusicScreen(
            music = musicState,
            listening = listeningState,
            visual = visual,
            hasXrSession = session != null,
            inSpace = inSpace,
            ready = ready,
            onListen = { listening.accept(ListeningIntent.ShowListening(space)) },
            onAddSongs = {
                importTarget = musicState.selectedId
                picker.launch(arrayOf("audio/*"))
            },
            onOpenMac = onMacMedia,
            onListening = listening::accept,
            onPlayback = music::accept,
            preview = { SpacePreview(music, visual, it) },
            transport = {
                val elapsed by music.transportPosition.collectAsStateWithLifecycle(initialValue = music.position)
                MusicTransport(musicState, elapsed, music::accept)
            },
        )
    }
}
