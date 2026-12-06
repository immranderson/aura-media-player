package com.tomdroid.auramediaplayer.music

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Owns document-provider access and persistable grants for the music library. */
internal class MusicRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: PlaylistStore,
) {
    private val visualPrefs = context.getSharedPreferences("music_visuals", Context.MODE_PRIVATE)
    var intensity: MotionIntensity
        get() = MotionIntensity.entries.firstOrNull { it.name == visualPrefs.getString("motion", null) } ?: MotionIntensity.Standard
        set(value) { visualPrefs.edit().putString("motion", value.name).apply() }

    fun playlists() = store.read()
    val selectedPlaylist get() = store.selected
    fun save(playlists: List<Playlist>, selectedId: String) = store.save(playlists, selectedId)

    suspend fun importSongs(uris: List<Uri>): List<Song> = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        uris.distinct().mapNotNull { uri ->
            try {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                return@mapNotNull null
            }
            val name = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Audio track"
            Song(UUID.randomUUID().toString(), uri.toString(), name)
        }
    }

    fun releaseUnused(uris: List<String>, keep: Set<String>) {
        for (uri in uris.distinct().filterNot { it in keep }) {
            try {
                context.contentResolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // The provider may already have revoked the grant.
            }
        }
    }
}
