package com.tomdroid.auramediaplayer.macmedia

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
internal class MacMediaViewModel @Inject constructor(
    private val repository: MacMediaRepository,
    private val offline: OfflineMacMedia,
    discovery: MacDiscovery,
) : ViewModel() {
    private val intents = Channel<MacMediaIntent>(Channel.UNLIMITED)
    private val mutableState = MutableStateFlow(rootState())
    val state = mutableState.asStateFlow()
    val downloads = offline.saved
    private val jobs = Channel<Pair<SavedMovie, Boolean>>(Channel.UNLIMITED)
    private val status = MutableStateFlow<String?>(null)
    val downloadStatus = status.asStateFlow()

    init {
        viewModelScope.launch {
            for ((movie, remove) in jobs) {
                try {
                    if (remove) offline.remove(movie) else {
                        status.value = "Saving ${movie.title}…"
                        offline.download(movie) { bytes, total ->
                            val size = if (total > 0) " / ${(total + 1048575) / 1048576}" else ""
                            status.value = "Saving ${movie.title} · ${bytes / 1048576}$size MiB"
                        }
                    }
                    status.value = null
                } catch (cancel: CancellationException) { throw cancel }
                catch (e: Exception) { status.value = "Download: ${e.localizedMessage}" }
            }
        }
    }

    fun saved(item: MacItem): Boolean {
        val current = state.value
        val uri = repository.streamUri(current.path + item.name, current.shareId)?.toString()
        return downloads.value.any { it.uri == uri }
    }

    fun save(item: MacItem) {
        val media = open(item) ?: return
        jobs.trySend(SavedMovie(media.uri.toString(), media.title) to false)
    }

    fun remove(movie: SavedMovie) { jobs.trySend(movie to true) }

    val nearby = discovery.observe()

    init {
        viewModelScope.launch {
            for (intent in intents) {
                try {
                    when (intent) {
                        is MacMediaIntent.ShowPairing -> {
                            val current = mutableState.value
                            if (current.mac == null && !current.busy) {
                                mutableState.value = current.copy(pairing = intent.screen, error = null)
                            }
                        }
                        is MacMediaIntent.Pair -> {
                            val offer = runCatching { MacPairing.parseQr(intent.link.trim()) }.getOrNull()
                                ?: throw MacMediaError("Use the pairing QR or link shown by Aura Share on the Mac.")
                            pair { repository.pair(offer) }
                        }
                        is MacMediaIntent.PairCode -> pair { repository.pair(intent.mac, intent.code) }
                        is MacMediaIntent.Enter -> {
                            val current = mutableState.value
                            val folder = intent.folder
                            if (folder.kind == MacItemKind.FOLDER && folder in current.items) {
                                if (folder.shareId != null) browse(emptyList(), folder.shareId)
                                else browse(current.path + folder.name, current.shareId)
                            }
                        }
                        MacMediaIntent.Up -> {
                            val current = mutableState.value
                            if (current.path.isEmpty()) browse(emptyList())
                            else browse(current.path.dropLast(1), current.shareId)
                        }
                        MacMediaIntent.Refresh -> if (repository.saved != null) {
                            val current = mutableState.value
                            browse(current.path, current.shareId)
                        }
                        is MacMediaIntent.Discovered -> {
                            val current = repository.saved?.endpoint
                            if (current?.pin == intent.endpoint.pin) {
                                val browser = mutableState.value
                                if (current != intent.endpoint) browse(browser.path, browser.shareId, intent.endpoint)
                                else if (browser.error != null) browse(browser.path, browser.shareId)
                            }
                        }
                        MacMediaIntent.Disconnect -> {
                            repository.disconnect()
                            mutableState.value = rootState()
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (required: MacPairingRequired) {
                    val previous = repository.saved
                    repository.disconnect()
                    mutableState.value = MacMediaState(
                        pairing = previous?.let { MacPairingScreen.Code(NearbyMac(it.name, required.endpoint)) }
                            ?: MacPairingScreen.Nearby,
                        error = "This Aura needs to pair again. Open Start Aura Share on the Mac for a code.",
                    )
                } catch (failure: Exception) {
                    mutableState.value = mutableState.value.copy(
                        busy = false,
                        error = if (failure is MacMediaError) failure.message
                            else "Can’t reach this Mac. Check that Aura Share is running and both devices are on the same network.",
                    )
                }
            }
        }
    }

    private fun rootState() = repository.saved.let { MacMediaState(mac = it?.name, folder = it?.folder, pin = it?.endpoint?.pin) }

    private suspend fun pair(connect: suspend () -> Unit) {
        mutableState.value = mutableState.value.copy(busy = true, error = null)
        connect()
        mutableState.value = rootState()
        browse(emptyList())
    }

    private suspend fun browse(path: List<String>, shareId: String? = null, discovered: MacEndpoint? = null) {
        val current = mutableState.value
        mutableState.value = current.copy(busy = true, error = null)
        val folder = repository.list(path, shareId, discovered)
        mutableState.value = current.copy(folder = folder.name, path = path, shareId = shareId,
            items = folder.items, busy = false, error = null)
    }

    fun accept(intent: MacMediaIntent) { intents.trySend(intent) }

    fun back(): Boolean {
        val intent = state.value.backIntent() ?: return false
        accept(intent)
        return true
    }

    fun open(item: MacItem): SharedMacMedia? {
        val current = state.value
        if (current.busy || item !in current.items) return null
        if (item.kind == MacItemKind.FOLDER) {
            accept(MacMediaIntent.Enter(item))
            return null
        }
        return repository.streamUri(current.path + item.name, current.shareId)?.let {
            SharedMacMedia(it, item.name, item.kind == MacItemKind.AUDIO, current.items.filter { sibling ->
                sibling.kind == MacItemKind.VIDEO
            }.mapNotNull { sibling ->
                repository.streamUri(current.path + sibling.name, current.shareId)?.let { uri ->
                    com.tomdroid.auramediaplayer.playback.RecentVideo(uri.toString(), sibling.name)
                }
            })
        }
    }
}
