package com.tomdroid.auramediaplayer.macmedia

import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

data class SharedMacMedia(val uri: Uri, val title: String, val audio: Boolean)

@Composable
fun MacMediaBrowser(onOpen: (SharedMacMedia) -> Unit, onClose: () -> Unit) {
    val model: MacMediaViewModel = viewModel()
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var selectedMac by remember { mutableStateOf<NearbyMac?>(null) }
    var showAlternatives by remember { mutableStateOf(false) }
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
    val back = {
        when {
            scanning -> onClose()
            state.mac == null && selectedMac != null && !state.busy -> selectedMac = null
            state.mac == null && showAlternatives && !state.busy -> showAlternatives = false
            state.path.isNotEmpty() && !state.busy -> model.accept(MacMediaIntent.Up)
            else -> onClose()
        }
    }
    BackHandler(onBack = back)

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row {
                Text("Mac media", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                TextButton(onClick = back) { Text(if (state.path.isNotEmpty()) "Up" else "Back") }
            }
            if (state.busy || scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
            val message = notice ?: state.error
            if (message != null) Text(message, color = MaterialTheme.colorScheme.error)
            when {
                state.mac == null -> {
                    val mac = selectedMac
                    when {
                        mac != null -> PairWithCode(mac, state.busy) { code -> useNetwork(MacMediaIntent.PairCode(mac, code)) }
                        showAlternatives -> {
                            Button(enabled = !state.busy && !scanning, onClick = {
                                notice = null
                                scanning = true
                                scope.launch {
                                    try {
                                        val offer = scanMacQr(context)
                                        if (offer != null) useNetwork(MacMediaIntent.Pair(offer))
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        notice = "The Google QR scanner couldn’t start. Try again or pair with the six-digit code."
                                    } finally {
                                        scanning = false
                                    }
                                }
                            }) { Text("Scan QR code") }
                            OutlinedTextField(link, { link = it.take(420) }, Modifier.fillMaxWidth(),
                                label = { Text("Pairing link") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                            TextButton(enabled = !state.busy && !scanning && link.isNotBlank(), onClick = {
                                val offer = link
                                link = ""
                                useNetwork(MacMediaIntent.Pair(offer))
                            }) { Text("Pair Mac") }
                        }
                        else -> {
                            Text("Open Aura Share on your Mac and choose a folder.")
                            TextButton(onClick = { showAlternatives = true }) { Text("Other ways to pair") }
                            if (localAccess) {
                                if (nearby.isEmpty()) Text("Looking for Macs on this Wi‑Fi…")
                                LazyColumn {
                                    items(nearby, key = { "${it.endpoint.host}:${it.endpoint.port}:${it.endpoint.pin}" }) { item ->
                                        TextButton(onClick = { selectedMac = item }, modifier = Modifier.fillMaxWidth()) {
                                            Text(item.name, Modifier.weight(1f))
                                        }
                                    }
                                }
                            } else Button(onClick = { useNetwork() }) { Text("Find nearby Macs") }
                        }
                    }
                }
                else -> {
                    LaunchedEffect(Unit) { selectedMac = null; showAlternatives = false }
                    Text(state.mac.orEmpty(), style = MaterialTheme.typography.titleMedium)
                    Text((listOfNotNull(state.folder) + state.path).joinToString(" / "))
                    Row {
                        TextButton(onClick = { useNetwork(MacMediaIntent.Refresh) }, enabled = !state.busy) { Text("Refresh") }
                        TextButton(onClick = { model.accept(MacMediaIntent.Disconnect) }, enabled = !state.busy) { Text("Forget Mac") }
                    }
                    if (state.items.isEmpty() && !state.busy && message == null) Text("No supported media in this folder.")
                    LazyColumn {
                        items(state.items, key = { it.name }) { item ->
                            TextButton(modifier = Modifier.fillMaxWidth(), enabled = !state.busy, onClick = {
                                if (item.kind == MacItemKind.FOLDER) model.accept(MacMediaIntent.Enter(item.name))
                                else model.stream(item)?.let(onOpen)
                            }) {
                                Text(item.name, Modifier.weight(1f))
                                Text(when (item.kind) {
                                    MacItemKind.FOLDER -> "Folder"
                                    MacItemKind.VIDEO -> "Video"
                                    MacItemKind.AUDIO -> "Audio"
                                })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PairWithCode(mac: NearbyMac, busy: Boolean, onPair: (String) -> Unit) {
    var code by remember(mac.endpoint) { mutableStateOf("") }
    Text(mac.name, style = MaterialTheme.typography.titleMedium)
    Text("Enter the six-digit code shown on the Mac.")
    OutlinedTextField(code, { code = it.filter { digit -> digit in '0'..'9' }.take(6) },
        label = { Text("Pairing code") }, singleLine = true, enabled = !busy,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    Button(onClick = { onPair(code) }, enabled = !busy && code.length == 6) { Text("Pair Mac") }
}
