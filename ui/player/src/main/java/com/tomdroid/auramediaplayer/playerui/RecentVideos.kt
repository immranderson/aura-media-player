package com.tomdroid.auramediaplayer.playerui

import android.net.Uri
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.tomdroid.auramediaplayer.playback.LocalPlayback

@Composable
fun RecentVideos(playback: LocalPlayback, onSelected: () -> Unit, modifier: Modifier = Modifier) {
    val videos by playback.recents.collectAsState()
    if (videos.isEmpty()) {
        Text("Videos you open from local storage will appear here.", modifier)
    } else {
        LazyColumn(modifier) {
            items(videos, key = { it.uri }) { video ->
                TextButton(modifier = Modifier.fillMaxWidth(), onClick = {
                    onSelected()
                    playback.open(Uri.parse(video.uri))
                }) {
                    Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
