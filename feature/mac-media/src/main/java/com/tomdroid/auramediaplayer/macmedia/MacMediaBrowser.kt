package com.tomdroid.auramediaplayer.macmedia

import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

data class SharedMacMedia(val uri: Uri, val title: String, val audio: Boolean,
    val siblings: List<com.tomdroid.auramediaplayer.playback.RecentVideo> = emptyList())

@Composable
fun MacMediaBrowser(onOpen: (SharedMacMedia) -> Unit, onClose: () -> Unit) {
    val model: MacMediaViewModel = viewModel()
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var pendingIntent by remember { mutableStateOf<MacMediaIntent?>(null) }
    val localPermission = "android.permission.ACCESS_LOCAL_NETWORK"
    var localAccess by remember {
        mutableStateOf(Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(localPermission) == PackageManager.PERMISSION_GRANTED)
    }
    val nearby = if (localAccess) model.nearby.collectAsStateWithLifecycle(initialValue = emptyList()).value else emptyList()
    LaunchedEffect(nearby, state.pin) {
        nearby.firstOrNull { it.endpoint.pin == state.pin }?.endpoint?.let { model.accept(MacMediaIntent.Discovered(it)) }
    }
    val network = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val intent = pendingIntent
        pendingIntent = null
        localAccess = granted
        if (granted) {
            intent?.let(model::accept)
        } else {
            notice = "Allow local network access to connect to the Mac."
        }
    }
    fun useNetwork(intent: MacMediaIntent? = null) {
        notice = null
        if (Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(localPermission) != PackageManager.PERMISSION_GRANTED) {
            pendingIntent = intent
            network.launch(localPermission)
        } else {
            localAccess = true
            intent?.let(model::accept)
        }
    }
    LaunchedEffect(Unit) {
        if (state.mac != null && (Build.VERSION.SDK_INT < 37 ||
                context.checkSelfPermission(localPermission) == PackageManager.PERMISSION_GRANTED)) {
            model.accept(MacMediaIntent.Refresh)
        }
    }
    val back = { if (scanning || !model.back()) onClose() }
    BackHandler(onBack = back)
    MacMediaScreen(
        state = state,
        nearby = nearby,
        localAccess = localAccess,
        scanning = scanning,
        notice = notice,
        onBack = back,
        onFindMacs = { useNetwork() },
        onScan = {
            notice = null
            scanning = true
            scope.launch {
                try {
                    scanMacQr(context)?.let { useNetwork(MacMediaIntent.Pair(it)) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    notice = "The Google QR scanner couldn’t start. Try again or pair with the six-digit code."
                } finally {
                    scanning = false
                }
            }
        },
        onIntent = { intent ->
            when (intent) {
                is MacMediaIntent.Pair, is MacMediaIntent.PairCode, MacMediaIntent.Refresh -> useNetwork(intent)
                else -> model.accept(intent)
            }
        },
        downloads = model.downloads.collectAsStateWithLifecycle().value,
        transfers = model.transfers.collectAsStateWithLifecycle().value,
        onRetry = model::retry,
        onSave = model::save,
        onRemove = model::remove,
        onSaved = { selected ->
            val folder = selected.uri.substringBeforeLast('/')
            val siblings = model.downloads.value.filter { it.uri.substringBeforeLast('/') == folder }.map {
                com.tomdroid.auramediaplayer.playback.RecentVideo(it.uri, it.title)
            }
            onOpen(SharedMacMedia(Uri.parse(selected.uri), selected.title, false, siblings))
        },
        isSaved = model::saved,
        uriFor = model::uriFor,
        onItem = { model.open(it)?.let(onOpen) },
    )
}
