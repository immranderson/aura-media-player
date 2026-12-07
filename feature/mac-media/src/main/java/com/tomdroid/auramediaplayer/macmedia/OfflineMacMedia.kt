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

    private val validators = context.getSharedPreferences("offline-validators", Context.MODE_PRIVATE)
    private fun partial(uri: String) = File(directory, path(uri).name + ".part")
    fun copied(movie: SavedMovie) = partial(movie.uri).length()

    suspend fun download(movie: SavedMovie, open: (Uri) -> java.net.HttpURLConnection = mac::stream,
        progress: suspend (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        val uri = Uri.parse(movie.uri)
        // A process can stop after the atomic rename and before the index is written.
        if (path(movie.uri).isFile) {
            if (local(uri) == null) indexCompleted(movie)
            return@withContext
        }
        var offset = copied(movie)
        val tag = validators.getString(movie.uri, null)
        if (tag == null) offset = 0
        // One full retry deals with a stale range or a helper that cannot validate its response.
        repeat(2) {
            val connection = open(uri)
            try {
                if (offset > 0) {
                    connection.setRequestProperty("Range", "bytes=$offset-")
                    connection.setRequestProperty("If-Range", tag)
                }
                val status = connection.responseCode
                val receivedTag = connection.getHeaderField("ETag")?.takeIf {
                    it.length >= 2 && it.startsWith('"') && it.endsWith('"')
                }
                val length = connection.contentLengthLong
                val total = when (status) {
                    200 -> {
                        offset = 0
                        length
                    }
                    206 -> {
                        val range = connection.getHeaderField("Content-Range").orEmpty()
                        val end = if (length > 0 && offset <= Long.MAX_VALUE - length) offset + length else 0
                        if (offset == 0L || tag == null || tag != receivedTag || end <= offset ||
                            range != "bytes $offset-${end - 1}/$end") {
                            if (offset == 0L) throw IOException("Mac returned an invalid byte range")
                            offset = 0
                            return@repeat
                        }
                        end
                    }
                    416 -> {
                        if (offset == 0L) throw IOException("Mac rejected the full download")
                        if (tag != null && tag == receivedTag && connection.getHeaderField("Content-Range") == "bytes */$offset") {
                            currentCoroutineContext().ensureActive()
                            finish(movie)
                            return@withContext
                        }
                        offset = 0
                        return@repeat
                    }
                    else -> throw IOException("Mac returned HTTP $status")
                }
                connection.inputStream.use { input ->
                    write(movie, total, offset, receivedTag, input, progress)
                }
                return@withContext
            } finally { connection.disconnect() }
        }
        throw IOException("Couldn’t obtain a complete file from the Mac")
    }

    private suspend fun write(movie: SavedMovie, total: Long, start: Long, tag: String?,
        input: java.io.InputStream, progress: suspend (Long, Long) -> Unit) {
        directory.mkdirs()
        val temp = partial(movie.uri)
        if (start == 0L) {
            // Truncate before committing the new identity. A killed process can never append
            // a new version to bytes from the previous one.
            temp.outputStream().close()
            if (!validators.edit().putString(movie.uri, tag).commit()) throw IOException("Couldn’t save download state")
        }
        if (temp.length() != start) throw IOException("Download position changed")
        if (total >= 0 && total - start > directory.usableSpace) throw IOException("There isn’t enough free storage on Aura.")
        var copied = start
        progress(copied, total)
        java.io.FileOutputStream(temp, true).use { output ->
            val buffer = ByteArray(128 * 1024)
            var reported = copied
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (total >= 0 && count > total - copied) throw IOException("Mac sent more bytes than expected")
                output.write(buffer, 0, count)
                copied += count
                if (copied - reported >= 1048576) { reported = copied; progress(copied, total) }
            }
            if (copied == 0L || total >= 0 && copied != total) throw IOException("Connection ended before the file was complete")
            output.fd.sync()
        }
        currentCoroutineContext().ensureActive()
        finish(movie)
    }

    private fun finish(movie: SavedMovie) {
        if (!partial(movie.uri).renameTo(path(movie.uri))) throw IOException("Couldn’t save this download.")
        indexCompleted(movie)
    }

    private fun indexCompleted(movie: SavedMovie) {
        if (!index.edit().putString(movie.uri, movie.title).commit()) throw IOException("Couldn’t index this download.")
        validators.edit().remove(movie.uri).apply()
        movies.value = readIndex()
    }

    suspend fun remove(movie: SavedMovie) = withContext(Dispatchers.IO) {
        partial(movie.uri).let { if (it.exists() && !it.delete()) throw IOException("Couldn’t remove the partial copy.") }
        validators.edit().remove(movie.uri).apply()
        val file = path(movie.uri)
        if (file.exists() && !file.delete()) throw IOException("Couldn’t remove the download.")
        index.edit().remove(movie.uri).apply()
        movies.value = readIndex()
    }
}
