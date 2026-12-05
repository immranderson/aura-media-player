package com.tomdroid.auramediaplayer.macmedia

import android.content.Context
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn

internal data class NearbyMac(val name: String, val endpoint: MacEndpoint)

internal class MacDiscovery @Inject constructor(@param:ApplicationContext private val context: Context) {
    fun observe() = callbackFlow<List<NearbyMac>> {
        val manager = context.getSystemService(NsdManager::class.java)
        if (manager == null) {
            close()
            return@callbackFlow
        }
        val executor = context.mainExecutor
        val callbacks = mutableMapOf<Pair<String, Network?>, NsdManager.ServiceInfoCallback>()
        val nearby = mutableMapOf<Pair<String, Network?>, NearbyMac>()
        var listening = true
        fun publish() {
            trySend(nearby.values.distinctBy { it.endpoint }.sortedBy { it.name })
        }
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) { close() }
            override fun onStartDiscoveryFailed(type: String, errorCode: Int) { close() }
            override fun onStopDiscoveryFailed(type: String, errorCode: Int) = Unit

            override fun onServiceFound(info: NsdServiceInfo) {
                val key = info.serviceName to info.network
                if (!listening || key in callbacks || callbacks.size >= 24) return
                val callback = object : NsdManager.ServiceInfoCallback {
                    override fun onServiceUpdated(service: NsdServiceInfo) {
                        if (callbacks[key] !== this) return
                        val mac = service.nearbyMac()
                        if (mac == null) nearby.remove(key) else nearby[key] = mac
                        publish()
                    }
                    override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) { callbacks.remove(key, this) }
                    override fun onServiceInfoCallbackUnregistered() = Unit
                    override fun onServiceLost() {
                        if (callbacks[key] === this) {
                            nearby.remove(key)
                            publish()
                        }
                    }
                }
                callbacks[key] = callback
                runCatching { manager.registerServiceInfoCallback(info, executor, callback) }
                    .onFailure { callbacks.remove(key) }
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                val key = info.serviceName to info.network
                callbacks.remove(key)?.let { runCatching { manager.unregisterServiceInfoCallback(it) } }
                nearby.remove(key)
                publish()
            }
        }
        runCatching { manager.discoverServices("_auramedia._tcp", NsdManager.PROTOCOL_DNS_SD, null as Network?, executor, discovery) }
            .onFailure { close() }
        awaitClose {
            listening = false
            runCatching { manager.stopServiceDiscovery(discovery) }
            callbacks.values.forEach { runCatching { manager.unregisterServiceInfoCallback(it) } }
            callbacks.clear()
        }
    }.flowOn(Dispatchers.Main.immediate)

    private fun NsdServiceInfo.nearbyMac(): NearbyMac? {
        val txt = attributes
        if (txt["v"]?.decodeToString() != "1") return null
        val host = txt["host"]?.decodeToString() ?: return null
        if (hostAddresses.none { it.hostAddress == host }) return null
        val pin = txt["pin"]?.decodeToString() ?: return null
        return runCatching { NearbyMac(serviceName, MacEndpoint(host, port, pin)) }.getOrNull()
    }
}
