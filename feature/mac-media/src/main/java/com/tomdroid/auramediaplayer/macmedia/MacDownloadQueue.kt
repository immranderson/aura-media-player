package com.tomdroid.auramediaplayer.macmedia

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal enum class DownloadPhase { Queued, Saving, Waiting, Removing }
internal data class DownloadEntry(val movie: SavedMovie, val bytes: Long, val total: Long,
    val phase: DownloadPhase = DownloadPhase.Queued, val error: String? = null, val removeRequested: Boolean = false)

/** Process-wide serial transfer owner. The persisted list is replayed on application startup. */
@Singleton
class MacDownloadQueue @Inject internal constructor(
    @ApplicationContext context: Context, private val offline: OfflineMacMedia,
) {
    private val prefs = context.getSharedPreferences("mac-download-queue", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val rows = MutableStateFlow(emptyList<DownloadEntry>())
    internal val entries = rows.asStateFlow()
    private var worker: Job? = null
    private var transfer: Job? = null
    private var active: SavedMovie? = null
    private val retryTimers = mutableMapOf<String, Job>()

    // All transitions run on the main dispatcher. The network and disk copy run on IO.
    fun start() {
        if (worker != null) return
        val saved = JSONArray(prefs.getString("queue", "[]"))
        rows.value = (0 until saved.length()).map { i ->
            val obj = saved.getJSONObject(i)
            val movie = SavedMovie(obj.getString("uri"), obj.getString("title"))
            DownloadEntry(movie, offline.copied(movie), obj.optLong("total", -1),
                if (obj.optBoolean("remove")) DownloadPhase.Removing else DownloadPhase.Queued, removeRequested = obj.optBoolean("remove"))
        }
        worker = scope.launch {
            for (signal in wake) {
                while (true) {
                    val entry = rows.value.firstOrNull { it.phase == DownloadPhase.Removing || it.phase == DownloadPhase.Queued } ?: break
                    active = entry.movie
                    val task = launch { process(entry) }
                    transfer = task
                    task.join()
                    transfer = null
                    active = null
                }
            }
        }
        wake.trySend(Unit)
    }

    internal fun enqueue(movie: SavedMovie, size: Long) {
        if (rows.value.any { it.movie.uri == movie.uri } || offline.saved.value.any { it.uri == movie.uri }) return
        rows.value += DownloadEntry(movie, offline.copied(movie), size)
        persist()
        wake.trySend(Unit)
    }

    internal fun retry(movie: SavedMovie) {
        retryTimers.remove(movie.uri)?.cancel()
        update(movie) { if (it.phase == DownloadPhase.Waiting) it.copy(phase = if (it.removeRequested) DownloadPhase.Removing else DownloadPhase.Queued, error = null) else it }
        wake.trySend(Unit)
    }

    internal fun remove(movie: SavedMovie) {
        retryTimers.remove(movie.uri)?.cancel()
        rows.value = rows.value.filterNot { it.movie.uri == movie.uri } +
            DownloadEntry(movie, 0, -1, DownloadPhase.Removing, removeRequested = true)
        persist()
        if (active?.uri == movie.uri) transfer?.cancel()
        wake.trySend(Unit)
    }

    private suspend fun process(entry: DownloadEntry) {
        val movie = entry.movie
        try {
            if (entry.phase == DownloadPhase.Removing) offline.remove(movie)
            else {
                update(movie) { it.copy(phase = DownloadPhase.Saving, error = null) }
                offline.download(movie) { bytes, total ->
                    withContext(Dispatchers.Main.immediate) {
                        update(movie) { it.copy(bytes = bytes, total = total) }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            rows.value = rows.value.filterNot { it.movie.uri == movie.uri }
            persist()
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) {
            update(movie) { it.copy(phase = DownloadPhase.Waiting, bytes = offline.copied(movie), error = error.localizedMessage) }
            if (entry.phase != DownloadPhase.Removing) retryTimers[movie.uri] = scope.launch {
                delay(30000)
                retryTimers.remove(movie.uri)
                retry(movie)
            }
        }
    }

    private fun update(movie: SavedMovie, change: (DownloadEntry) -> DownloadEntry) {
        rows.value = rows.value.map { if (it.movie.uri == movie.uri) change(it) else it }
    }

    private fun persist() {
        val items = JSONArray()
        rows.value.forEach { row ->
            items.put(JSONObject().put("uri", row.movie.uri).put("title", row.movie.title).put("total", row.total)
                .put("remove", row.removeRequested))
        }
        prefs.edit().putString("queue", items.toString()).apply()
    }
}
