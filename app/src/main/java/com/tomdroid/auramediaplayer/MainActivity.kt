package com.tomdroid.auramediaplayer

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.xr.compose.platform.LocalSession
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.scenecore.scene
import com.tomdroid.auramediaplayer.cinema.CinemaPreferences
import com.tomdroid.auramediaplayer.cinema.ImmersivePlayer
import com.tomdroid.auramediaplayer.music.MusicPlayer
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import com.tomdroid.auramediaplayer.playerui.WindowPlayer
import com.tomdroid.auramediaplayer.ui.theme.AuraMediaPlayerTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.delay

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val playback: LocalPlayback by viewModels()
    @Inject lateinit var cinemaPreferences: CinemaPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AuraMediaPlayerTheme {
                PlayerApp()
            }
        }
    }

    @Composable
    private fun PlayerApp() {
        val session = LocalSession.current
        val spatial = LocalSpatialCapabilities.current.isSpatialUiEnabled
        var showMusic by rememberSaveable { mutableStateOf(false) }
        val openMusic = {
            playback.pause()
            showMusic = true
        }
        var enterAfterPicking by rememberSaveable { mutableStateOf(false) }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(playback::open)
            if (uri != null && enterAfterPicking && !spatial) session?.scene?.requestFullSpace()
            enterAfterPicking = false
        }
        // Some providers report AVI and MKV files as generic binary documents.
        val openVideo = {
            enterAfterPicking = session != null && (spatial || playback.title == null)
            picker.launch(arrayOf("*/*"))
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

        if (showMusic) {
            MusicPlayer(session, onVideo = { showMusic = false })
        } else if (session != null && spatial) {
            ImmersivePlayer(session, playback, cinemaPreferences, openVideo, openMusic)
        } else {
            WindowPlayer(
                playback = playback,
                onOpen = openVideo,
                onMusic = openMusic,
                onFullSpace = session?.takeIf { playback.title != null }?.let { { it.scene.requestFullSpace() } },
            )
        }
    }
}
