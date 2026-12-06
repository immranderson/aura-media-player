package com.tomdroid.auramediaplayer.playerui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.tomdroid.auramediaplayer.playback.LocalPlayback
import com.tomdroid.auramediaplayer.playback.RecentVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun OpenSeriesFolder(playback: LocalPlayback) {
    var files by remember { mutableStateOf<List<RecentVideo>?>(null) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) scope.launch {
            try {
                files = playback.folder(tree)
                message = "No videos in this folder."
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { files = emptyList(); message = "Couldn’t read the selected folder." }
        }
    }
    TextButton(onClick = { picker.launch(null) }) { Text("Series folder") }
    files?.let { entries ->
        AlertDialog(onDismissRequest = { files = null }, title = { Text("Play from folder") },
            text = { if (entries.isEmpty()) Text(message) else LazyColumn {
                items(entries, key = { it.uri }) { item ->
                    TextButton(onClick = {
                        playback.openShared(Uri.parse(item.uri), item.title, entries)
                        files = null
                    }) { Text(item.title) }
                }
            } }, confirmButton = { TextButton(onClick = { files = null }) { Text("Close") } })
    }
}
