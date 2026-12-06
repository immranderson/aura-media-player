package com.tomdroid.auramediaplayer.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private enum class PlaylistDialog(val label: String, val title: String) {
    CREATE("New playlist", "New playlist"),
    RENAME("Rename", "Rename playlist"),
    DELETE("Delete", "Delete playlist?"),
}

@Composable
internal fun PlaylistPanel(
    list: Playlist,
    playlists: List<Playlist>,
    currentId: String?,
    importing: Boolean,
    addSongs: () -> Unit,
    onSong: (Int) -> Unit,
    onIntent: (MusicIntent) -> Unit,
    modifier: Modifier,
) {
    var choose by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf(false) }
    var dialog by rememberSaveable { mutableStateOf<PlaylistDialog?>(null) }
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { choose = true }) {
                    Text(list.name + " ▾", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DropdownMenu(expanded = choose, onDismissRequest = { choose = false }) {
                    playlists.forEach { item ->
                        DropdownMenuItem(text = { Text(item.name) }, onClick = { onIntent(MusicIntent.Choose(item.id)); choose = false })
                    }
                    DropdownMenuItem(text = { Text("New playlist") }, onClick = { choose = false; dialog = PlaylistDialog.CREATE })
                }
            }
            TextButton(onClick = addSongs, enabled = !importing) { Text(if (importing) "Adding…" else "Add tracks") }
            Box {
                TextButton(onClick = { manage = true }) { Text("Manage") }
                DropdownMenu(expanded = manage, onDismissRequest = { manage = false }) {
                    PlaylistDialog.entries.forEach { action ->
                        DropdownMenuItem(text = { Text(action.label) }, onClick = { manage = false; dialog = action })
                    }
                }
            }
        }
        if (list.songs.isEmpty()) Text("Add local audio files to this playlist.", Modifier.padding(vertical = 12.dp))
        LazyColumn {
            itemsIndexed(list.songs, key = { _, song -> song.id }) { index, song ->
                var menu by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(song.name, Modifier.weight(1f).clickable { onSong(index) }.padding(vertical = 14.dp),
                        color = if (song.id == currentId) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Box {
                        TextButton(onClick = { menu = true }) { Text("Edit") }
                        DropdownMenu(menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Move up") }, enabled = index > 0,
                                onClick = { menu = false; onIntent(MusicIntent.Move(index, -1)) })
                            DropdownMenuItem(text = { Text("Move down") }, enabled = index < list.songs.lastIndex,
                                onClick = { menu = false; onIntent(MusicIntent.Move(index, 1)) })
                            DropdownMenuItem(text = { Text("Remove") }, onClick = { menu = false; onIntent(MusicIntent.Remove(index)) })
                        }
                    }
                }
                HorizontalDivider()
            }
        }
    }
    val action = dialog ?: return
    var name by rememberSaveable(action) { mutableStateOf(if (action == PlaylistDialog.RENAME) list.name else "") }
    AlertDialog(onDismissRequest = { dialog = null },
        title = { Text(action.title) },
        text = {
            if (action == PlaylistDialog.DELETE) Text("Remove “${list.name}” from your playlists? Your audio files stay on your device.")
            else OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Playlist name") })
        }, confirmButton = {
            TextButton(enabled = action == PlaylistDialog.DELETE || name.isNotBlank(), onClick = {
                when (action) { PlaylistDialog.DELETE -> onIntent(MusicIntent.Delete); PlaylistDialog.RENAME -> onIntent(MusicIntent.Rename(name)); PlaylistDialog.CREATE -> onIntent(MusicIntent.Create(name)) }
                dialog = null
            }) { Text(if (action == PlaylistDialog.DELETE) "Delete" else "Save") }
        }, dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } })
}
