package com.tomdroid.auramediaplayer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.xr.compose.platform.LocalSession
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.scenecore.scene
import com.tomdroid.auramediaplayer.cinema.ImmersivePlayer
import com.tomdroid.auramediaplayer.music.MusicPlayer
import com.tomdroid.auramediaplayer.music.SharedMusicTrack
import com.tomdroid.auramediaplayer.macmedia.MacMediaBrowser
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import com.tomdroid.auramediaplayer.playerui.WindowPlayer
import com.tomdroid.auramediaplayer.playerui.theme.AuraMediaPlayerTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val playback: LocalPlayback by viewModels()
    private val incomingVideo = MutableStateFlow<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receiveVideo(intent)
        enableEdgeToEdge()
        setContent {
            AuraMediaPlayerTheme {
                PlayerApp()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receiveVideo(intent)
    }

    private fun receiveVideo(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND || intent.type?.startsWith("video/") != true) return
        val clip = intent.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri
        val uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: clip
        if (uri?.scheme == "content") incomingVideo.value = uri
    }

    @Composable
    private fun PlayerApp() {
        val session = LocalSession.current
        val spatial = LocalSpatialCapabilities.current.isSpatialUiEnabled
        var showMusic by rememberSaveable { mutableStateOf(false) }
        var showMac by rememberSaveable { mutableStateOf(false) }
        var returnToFullSpace by rememberSaveable { mutableStateOf(false) }
        var pendingTrack by remember { mutableStateOf<SharedMusicTrack?>(null) }
        val sharedVideo by incomingVideo.collectAsStateWithLifecycle()
        LaunchedEffect(sharedVideo) {
            val uri = sharedVideo ?: return@LaunchedEffect
            incomingVideo.value = null
            showMac = false
            showMusic = false
            playback.open(uri)
        }
        val openMac = {
            playback.pause()
            returnToFullSpace = spatial
            showMac = true
            if (spatial) session?.scene?.requestHomeSpace()
            Unit
        }
        val openMusic = {
            playback.pause()
            showMusic = true
        }
        var enterAfterPicking by rememberSaveable { mutableStateOf(false) }
        val openPickedVideo: (Uri?) -> Unit = { uri ->
            uri?.let(playback::open)
            if (uri != null && enterAfterPicking && !spatial) session?.scene?.requestFullSpace()
            enterAfterPicking = false
        }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            playback.openSelection(uris)
            if (uris.isNotEmpty() && enterAfterPicking && !spatial) session?.scene?.requestFullSpace()
            enterAfterPicking = false
        }
        val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), openPickedVideo)
        // Some providers report AVI and MKV files as generic binary documents.
        val openVideo = {
            enterAfterPicking = session != null && (spatial || playback.title == null)
            picker.launch(arrayOf("*/*"))
        }
        val openPhotos = {
            enterAfterPicking = session != null && (spatial || playback.title == null)
            photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        }

        DisposableEffect(playback) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) playback.pause()
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        LaunchedEffect(playback.playing) {
            if (playback.playing) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                try {
                    while (true) {
                        playback.updateProgress()
                        delay(250L)
                    }
                } finally {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }

        if (!showMac && !showMusic) com.tomdroid.auramediaplayer.playerui.NextEpisodePrompt(playback)
        if (showMac) {
            fun closeMac() {
                showMac = false
                if (returnToFullSpace) session?.scene?.requestFullSpace()
            }
            MacMediaBrowser(
                onOpen = { item ->
                    playback.pause()
                    showMusic = item.audio
                    if (item.audio) pendingTrack = SharedMusicTrack(item.uri, item.title)
                    else playback.openShared(item.uri, item.title, item.siblings)
                    closeMac()
                },
                onClose = ::closeMac,
            )
        } else if (showMusic) {
            MusicPlayer(session, onVideo = { showMusic = false }, onMacMedia = openMac,
                sharedTrack = pendingTrack, onSharedTrackOpened = { pendingTrack = null })
        } else if (session != null && spatial) {
            ImmersivePlayer(session, playback, openVideo, openMusic, onMacMedia = openMac, onPhotos = openPhotos)
        } else {
            WindowPlayer(
                playback = playback,
                onOpen = openVideo,
                onMusic = openMusic,
                onMacMedia = openMac,
                onPhotos = openPhotos,
                onFullSpace = session?.takeIf { playback.title != null }?.let { { it.scene.requestFullSpace() } },
            )
        }
    }
}
