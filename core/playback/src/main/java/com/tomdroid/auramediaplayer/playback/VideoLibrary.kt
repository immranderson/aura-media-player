package com.tomdroid.auramediaplayer.playback

import android.content.Context
import android.content.Intent
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class RecentVideo(val uri: String, val title: String)

@Singleton
class VideoLibrary @Inject constructor(@ApplicationContext private val context: Context) {
    private val store = context.getSharedPreferences("video_library", Context.MODE_PRIVATE)
    private val mutableRecents = MutableStateFlow(load())
    val recents = mutableRecents.asStateFlow()

    private fun load(): List<RecentVideo> = runCatching {
        val array = JSONArray(store.getString("recents", "[]"))
        List(array.length()) { index ->
            val row = array.getJSONObject(index)
            RecentVideo(row.getString("uri"), row.getString("title"))
        }
    }.getOrDefault(emptyList())

    internal fun remember(uri: Uri, title: String) {
        val resolver = context.contentResolver
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission }) return
        }
        val key = uri.normalizeScheme().toString()
        val next = (listOf(RecentVideo(key, title)) + mutableRecents.value.filterNot { it.uri == key }).take(30)
        val array = JSONArray()
        next.forEach { array.put(JSONObject().put("uri", it.uri).put("title", it.title)) }
        store.edit().putString("recents", array.toString()).apply()
        mutableRecents.value = next
    }
}
