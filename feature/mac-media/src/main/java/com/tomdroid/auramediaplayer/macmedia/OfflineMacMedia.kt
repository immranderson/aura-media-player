package com.tomdroid.auramediaplayer.macmedia

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

internal data class SavedMovie(val uri: String, val title: String)

@Singleton
internal class OfflineMacMedia @Inject constructor(@ApplicationContext context: Context, private val mac: MacMediaRepository) {
    private val directory = File(context.noBackupFilesDir, "offline-movies")
    private val index = context.getSharedPreferences("offline-movies", Context.MODE_PRIVATE)
    private val movies = MutableStateFlow(readIndex())
    val saved = movies.asStateFlow()

    private fun path(uri: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(uri.toByteArray())
        return File(directory, android.util.Base64.encodeToString(digest, 11))
    }
    private fun readIndex() = index.all.mapNotNull { (uri, title) ->
        if (title is String && path(uri).isFile) SavedMovie(uri, title) else null
    }.sortedBy { it.title.lowercase() }

    fun local(uri: Uri) = if (index.contains(uri.toString())) path(uri.toString()).takeIf(File::isFile) else null

    suspend fun download(movie: SavedMovie, progress: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        val uri = Uri.parse(movie.uri)
        if (local(uri) != null) return@withContext
        val connection = mac.stream(uri)
        try {
            if (connection.responseCode != 200) throw IOException("Mac returned HTTP ${connection.responseCode}")
            connection.inputStream.use { input -> saveStream(movie, connection.contentLengthLong, input, progress) }
        } finally { connection.disconnect() }
    }

    internal suspend fun saveStream(movie: SavedMovie, total: Long, input: java.io.InputStream,
        progress: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        directory.mkdirs()
        if (total > directory.usableSpace) throw IOException("There isn’t enough free storage on Aura.")
        val temp = File.createTempFile("download-", ".part", directory)
        try {
            var copied = 0L
            temp.outputStream().use { output ->
                val buffer = ByteArray(128 * 1024)
                var reported = -1L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    copied += count
                    if (copied / 1048576 != reported) {
                        reported = copied / 1048576
                        progress(copied, total)
                    }
                }
            }
            if (copied == 0L || total >= 0 && copied != total) throw IOException("Incomplete download. Try saving again.")
            if (!temp.renameTo(path(movie.uri))) throw IOException("Couldn’t save this download.")
            index.edit().putString(movie.uri, movie.title).apply()
            movies.value = readIndex()
        } finally { temp.delete() }
    }

    suspend fun remove(movie: SavedMovie) = withContext(Dispatchers.IO) {
        val file = path(movie.uri)
        if (file.exists() && !file.delete()) throw IOException("Couldn’t remove the download.")
        index.edit().remove(movie.uri).apply()
        movies.value = readIndex()
    }
}
