package com.tomdroid.auramediaplayer.music

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

internal data class Song(val id: String, val uri: String, val name: String)
internal data class Playlist(val id: String, val name: String, val songs: List<Song> = emptyList()) {
    fun move(from: Int, to: Int): Playlist {
        if (from !in songs.indices || to !in songs.indices || from == to) return this
        return copy(songs = songs.toMutableList().apply { add(to, removeAt(from)) })
    }
    companion object {
        fun create(name: String) = Playlist(UUID.randomUUID().toString(), name.trim())
    }
}

@Singleton
internal class PlaylistStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("music_library", Context.MODE_PRIVATE)

    fun read(): List<Playlist> {
        val lists = JSONArray(prefs.getString("playlists", "[]"))
        return List(lists.length()) { i ->
            val list = lists.getJSONObject(i)
            val entries = list.getJSONArray("songs")
            Playlist(list.getString("id"), list.getString("name"), List(entries.length()) { j ->
                val song = entries.getJSONObject(j)
                Song(song.getString("id"), song.getString("uri"), song.getString("name"))
            })
        }
    }

    val selected: String? get() = prefs.getString("selected", null)

    fun save(lists: List<Playlist>, selected: String) {
        val array = JSONArray()
        for (playlist in lists) {
            val songs = JSONArray()
            for (song in playlist.songs) {
                songs.put(JSONObject().put("id", song.id).put("uri", song.uri).put("name", song.name))
            }
            array.put(JSONObject().put("id", playlist.id).put("name", playlist.name).put("songs", songs))
        }
        prefs.edit().putString("playlists", array.toString()).putString("selected", selected).apply()
    }
}
