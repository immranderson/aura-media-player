package com.tomdroid.auramediaplayer.macmedia

internal sealed interface MacPairingScreen {
    data object Nearby : MacPairingScreen
    data object Alternatives : MacPairingScreen
    data class Code(val mac: NearbyMac) : MacPairingScreen
}

internal data class MacMediaState(
    val mac: String? = null,
    val folder: String? = null,
    val pin: String? = null,
    val path: List<String> = emptyList(),
    val shareId: String? = null,
    val items: List<MacItem> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
    val pairing: MacPairingScreen = MacPairingScreen.Nearby,
) {
    val canGoUp get() = shareId != null || path.isNotEmpty()
}

internal sealed interface MacMediaIntent {
    data class ShowPairing(val screen: MacPairingScreen) : MacMediaIntent
    data class Pair(val link: String) : MacMediaIntent
    data class PairCode(val mac: NearbyMac, val code: String) : MacMediaIntent
    data class Enter(val folder: MacItem) : MacMediaIntent
    data class Discovered(val endpoint: MacEndpoint) : MacMediaIntent
    data object Up : MacMediaIntent
    data object Refresh : MacMediaIntent
    data object Disconnect : MacMediaIntent
}

internal fun MacMediaState.backIntent(): MacMediaIntent? = when {
    busy -> null
    mac == null && pairing != MacPairingScreen.Nearby -> MacMediaIntent.ShowPairing(MacPairingScreen.Nearby)
    canGoUp -> MacMediaIntent.Up
    else -> null
}
