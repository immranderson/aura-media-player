package com.tomdroid.auramediaplayer.macmedia

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.tomdroid.auramediaplayer.playerui.theme.AuraMediaPlayerTheme

@Composable
internal fun MacMediaScreen(
    state: MacMediaState,
    nearby: List<NearbyMac>,
    localAccess: Boolean,
    scanning: Boolean,
    notice: String?,
    onBack: () -> Unit,
    onFindMacs: () -> Unit,
    onScan: () -> Unit,
    onIntent: (MacMediaIntent) -> Unit,
    onItem: (MacItem) -> Unit,
    downloads: List<SavedMovie> = emptyList(),
    transfers: List<DownloadEntry> = emptyList(),
    onRetry: (SavedMovie) -> Unit = {},
    onSave: (MacItem) -> Unit = {},
    onRemove: (SavedMovie) -> Unit = {},
    onSaved: (SavedMovie) -> Unit = {},
    isSaved: (MacItem) -> Boolean = { false },
    uriFor: (MacItem) -> String? = { null },
) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row {
                Text("Mac media", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                TextButton(onClick = onBack) { Text(if (state.canGoUp) "Up" else "Back") }
            }
            var offline by remember { mutableStateOf(false) }
            FilterChip(selected = offline, onClick = { offline = !offline }, label = { Text("On Aura · ${downloads.size}" + if (transfers.isEmpty()) "" else " · ${transfers.size} transfers") })

            if (offline) {
                if (downloads.isEmpty() && transfers.isEmpty()) Text("Choose Save on a movie in a shared Mac folder.")
                LazyColumn {
                    items(transfers, key = { "transfer:" + it.movie.uri }) { row ->
                        Column {
                            Text(row.movie.title, style = MaterialTheme.typography.titleMedium)
                            val remaining = if (row.total >= 0) " · ${((row.total - row.bytes).coerceAtLeast(0) + 1048575) / 1048576} MiB left" else ""
                            Text("${row.phase.name} · ${row.bytes / 1048576} MiB saved$remaining")
                            row.error?.let { Text(it) }
                            Row {
                                if (row.phase == DownloadPhase.Waiting) TextButton(onClick = { onRetry(row.movie) }) { Text("Retry") }
                                TextButton(onClick = { onRemove(row.movie) }) { Text("Remove") }
                            }
                        }
                    }
                    items(downloads, key = { it.uri }) { movie ->
                        Row {
                            TextButton(modifier = Modifier.weight(1f), onClick = { onSaved(movie) }) { Text(movie.title) }
                            TextButton(onClick = { onRemove(movie) }) { Text("Remove") }
                        }
                    }
                }
                return@Column
            }
            if (state.busy || scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
            val message = notice ?: state.error
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (state.mac == null) {
                PairingContent(state, nearby, localAccess, scanning, onFindMacs, onScan, onIntent)
            } else {
                SharedFolderContent(state, showEmpty = message == null, onIntent, onItem, onSave, isSaved, { item -> transfers.firstOrNull { it.movie.uri == uriFor(item) } }, onRetry)
            }
        }
    }
}

@Composable
private fun PairingContent(
    state: MacMediaState,
    nearby: List<NearbyMac>,
    localAccess: Boolean,
    scanning: Boolean,
    onFindMacs: () -> Unit,
    onScan: () -> Unit,
    onIntent: (MacMediaIntent) -> Unit,
) {
    when (val pairing = state.pairing) {
        is MacPairingScreen.Code -> PairWithCode(pairing.mac, state.busy) { onIntent(MacMediaIntent.PairCode(pairing.mac, it)) }
        MacPairingScreen.Alternatives -> PairingAlternatives(!state.busy && !scanning, onScan) { onIntent(MacMediaIntent.Pair(it)) }
        MacPairingScreen.Nearby -> {
            Text("Open Aura Share on your Mac and choose a folder.")
            TextButton(onClick = { onIntent(MacMediaIntent.ShowPairing(MacPairingScreen.Alternatives)) }) {
                Text("Other ways to pair")
            }
            if (localAccess) {
                if (nearby.isEmpty()) Text("Looking for Macs on this Wi‑Fi…")
                LazyColumn {
                    items(nearby, key = { "${it.endpoint.host}:${it.endpoint.port}:${it.endpoint.pin}" }) { mac ->
                        TextButton(
                            onClick = { onIntent(MacMediaIntent.ShowPairing(MacPairingScreen.Code(mac))) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(mac.name, Modifier.weight(1f)) }
                    }
                }
            } else Button(onClick = onFindMacs) { Text("Find nearby Macs") }
        }
    }
}

@Composable
private fun PairingAlternatives(enabled: Boolean, onScan: () -> Unit, onPair: (String) -> Unit) {
    var link by remember { mutableStateOf("") }
    Button(enabled = enabled, onClick = onScan) { Text("Scan QR code") }
    OutlinedTextField(link, { link = it.take(420) }, Modifier.fillMaxWidth(),
        label = { Text("Pairing link") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
    TextButton(enabled = enabled && link.isNotBlank(), onClick = {
        val offer = link
        link = ""
        onPair(offer)
    }) { Text("Pair Mac") }
}

@Composable
private fun SharedFolderContent(
    state: MacMediaState,
    showEmpty: Boolean,
    onIntent: (MacMediaIntent) -> Unit,
    onItem: (MacItem) -> Unit,
    onSave: (MacItem) -> Unit,
    isSaved: (MacItem) -> Boolean,
    transferFor: (MacItem) -> DownloadEntry?,
    onRetry: (SavedMovie) -> Unit,
) {
    Text(state.mac.orEmpty(), style = MaterialTheme.typography.titleMedium)
    Text((listOfNotNull(state.folder) + state.path).joinToString(" / "))
    Row {
        TextButton(onClick = { onIntent(MacMediaIntent.Refresh) }, enabled = !state.busy) { Text("Refresh") }
        TextButton(onClick = { onIntent(MacMediaIntent.Disconnect) }, enabled = !state.busy) { Text("Forget Mac") }
    }
    if (state.items.isEmpty() && !state.busy && showEmpty) Text("No supported media in this folder.")
    LazyColumn {
        items(state.items, key = { it.shareId ?: it.name }) { item ->
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(modifier = Modifier.weight(1f), enabled = !state.busy, onClick = { onItem(item) }) {
                Text(item.name, Modifier.weight(1f))
                Text(when (item.kind) {
                    MacItemKind.FOLDER -> "Folder"
                    MacItemKind.VIDEO -> "Video"
                    MacItemKind.AUDIO -> "Audio"
                })
            }
            if (item.kind == MacItemKind.VIDEO) {
                val saved = isSaved(item)
                val size = if (item.bytes >= 0) " · ${(item.bytes + 1048575) / 1048576} MiB" else ""
                val transfer = transferFor(item)
                TextButton(enabled = !saved && !state.busy && (transfer == null || transfer.phase == DownloadPhase.Waiting),
                    onClick = { if (transfer == null) onSave(item) else onRetry(transfer.movie) }) {
                    Text(when {
                        saved -> "On Aura"
                        transfer == null -> "Save$size"
                        transfer.phase == DownloadPhase.Waiting -> "Retry"
                        transfer.phase == DownloadPhase.Saving && transfer.total > 0 ->
                            "${(transfer.bytes * 100.0 / transfer.total).toInt()}%"
                        else -> transfer.phase.name
                    })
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
    Text("Open Start Aura Share.command on the Mac to show a code, even when sharing is already running.",
        style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(code, { code = it.filter { digit -> digit in '0'..'9' }.take(6) },
        label = { Text("Pairing code") }, singleLine = true, enabled = !busy,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    Button(onClick = { onPair(code) }, enabled = !busy && code.length == 6) { Text("Pair Mac") }
}

@Preview(name = "Pairing options", widthDp = 560, heightDp = 420)
@Composable
internal fun MacPairingPreview() = PreviewMacMedia(MacMediaState(pairing = MacPairingScreen.Alternatives))

@Preview(name = "Six-digit pairing", widthDp = 560, heightDp = 420)
@Composable
internal fun MacPairingCodePreview() = PreviewMacMedia(MacMediaState(
    pairing = MacPairingScreen.Code(NearbyMac("MacBook", MacEndpoint("192.168.1.20", 8443, "0".repeat(64)))),
))

@Preview(name = "Shared folders", widthDp = 560, heightDp = 420)
@Composable
internal fun MacFoldersPreview() = PreviewMacMedia(MacMediaState(
    mac = "MacBook",
    items = listOf(
        MacItem("Movies", MacItemKind.FOLDER, "movies"),
        MacItem("Concerts", MacItemKind.FOLDER, "concerts"),
    ),
))

@Composable
private fun PreviewMacMedia(state: MacMediaState) {
    AuraMediaPlayerTheme {
        MacMediaScreen(state, emptyList(), localAccess = true, scanning = false, notice = null,
            onBack = {}, onFindMacs = {}, onScan = {}, onIntent = {}, onItem = {})
    }
}
