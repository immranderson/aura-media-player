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

internal data class MacMediaState(
    val mac: String? = null,
    val folder: String? = null,
    val pin: String? = null,
    val path: List<String> = emptyList(),
    val items: List<MacItem> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
)

internal sealed interface MacMediaIntent {
    data class Pair(val link: String) : MacMediaIntent
    data class PairCode(val mac: NearbyMac, val code: String) : MacMediaIntent
    data class Enter(val name: String) : MacMediaIntent
    data class Discovered(val endpoint: MacEndpoint) : MacMediaIntent
    data object Up : MacMediaIntent
    data object Refresh : MacMediaIntent
    data object Disconnect : MacMediaIntent
}

@HiltViewModel
internal class MacMediaViewModel @Inject constructor(
    private val repository: MacMediaRepository,
    discovery: MacDiscovery,
) : ViewModel() {
    private val intents = Channel<MacMediaIntent>(Channel.UNLIMITED)
    private val mutableState = MutableStateFlow(rootState())
    val state = mutableState.asStateFlow()
    val nearby = discovery.observe()

    init {
        viewModelScope.launch {
            for (intent in intents) {
                try {
                    when (intent) {
                        is MacMediaIntent.Pair -> {
                            val offer = runCatching { MacPairing.parseQr(intent.link.trim()) }.getOrNull()
                                ?: throw MacMediaError("Use the pairing QR or link shown by Aura Share on the Mac.")
                            pair { repository.pair(offer) }
                        }
                        is MacMediaIntent.PairCode -> pair { repository.pair(intent.mac, intent.code) }
                        is MacMediaIntent.Enter -> {
                            val current = mutableState.value
                            if (current.items.any { it.kind == MacItemKind.FOLDER && it.name == intent.name }) {
                                browse(current.path + intent.name)
                            }
                        }
                        MacMediaIntent.Up -> browse(mutableState.value.path.dropLast(1))
                        MacMediaIntent.Refresh -> if (repository.saved != null) browse(mutableState.value.path)
                        is MacMediaIntent.Discovered -> {
                            val current = repository.saved?.endpoint
                            if (current?.pin == intent.endpoint.pin) {
                                if (current != intent.endpoint) browse(emptyList(), intent.endpoint)
                                else if (mutableState.value.error != null) browse(emptyList())
                            }
                        }
                        MacMediaIntent.Disconnect -> {
                            repository.disconnect()
                            mutableState.value = rootState()
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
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

    private suspend fun browse(path: List<String>, discovered: MacEndpoint? = null) {
        val current = mutableState.value
        mutableState.value = current.copy(busy = true, error = null)
        val folder = repository.list(path, discovered)
        mutableState.value = current.copy(folder = folder.name, path = path, items = folder.items, busy = false, error = null)
    }

    fun accept(intent: MacMediaIntent) { intents.trySend(intent) }

    fun stream(item: MacItem): SharedMacMedia? {
        val current = state.value
        if (current.busy || item.kind == MacItemKind.FOLDER || item !in current.items) return null
        return repository.streamUri(current.path + item.name)?.let {
            SharedMacMedia(it, item.name, item.kind == MacItemKind.AUDIO)
        }
    }
}
