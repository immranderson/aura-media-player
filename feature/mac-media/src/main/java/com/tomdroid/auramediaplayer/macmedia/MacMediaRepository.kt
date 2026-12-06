package com.tomdroid.auramediaplayer.macmedia

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal enum class MacItemKind { FOLDER, VIDEO, AUDIO }
internal data class MacItem(val name: String, val kind: MacItemKind, val shareId: String? = null, val bytes: Long = -1)
private val shareIdPattern = Regex("[0-9a-f]{32}")
private const val SHARE_SEGMENT = ".share"
internal data class MacFolder(val name: String, val items: List<MacItem>)

internal data class MacConnection(
    val endpoint: MacEndpoint,
    val token: String,
    val name: String,
    val folder: String,
    val tls: SSLSocketFactory,
) {
    fun open(route: String, path: String, shareId: String? = null): HttpsURLConnection =
        connect(endpoint, tls, route + "?path=" + URLEncoder.encode(path, "UTF-8") +
            (shareId?.let { "&share=$it" } ?: "")).apply {
            setRequestProperty("Authorization", "Bearer $token")
        }
}

private fun connect(endpoint: MacEndpoint, tls: SSLSocketFactory, route: String): HttpsURLConnection =
    (URL("https://${endpoint.host}:${endpoint.port}$route").openConnection(java.net.Proxy.NO_PROXY) as HttpsURLConnection)
        .apply {
            sslSocketFactory = tls
            instanceFollowRedirects = false
            connectTimeout = 5_000
            readTimeout = 12_000
            useCaches = false
            setRequestProperty("Accept-Encoding", "identity")
        }

private fun pinnedSocketFactory(pin: String): SSLSocketFactory {
    val wanted = pin.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    val trust = object : X509TrustManager {
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
            throw CertificateException("Client certificate is not expected")
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val certificate = chain.firstOrNull() ?: throw CertificateException("Mac certificate is absent")
            val digest = MessageDigest.getInstance("SHA-256")
            val keyPin = digest.digest(certificate.publicKey.encoded)
            // Older helpers used the certificate digest. Current helpers keep the key across certificate renewals.
            if (!MessageDigest.isEqual(wanted, keyPin) && !MessageDigest.isEqual(wanted, digest.digest(certificate.encoded))) {
                throw CertificateException("The Mac identity changed")
            }
            certificate.checkValidity()
        }
    }
    return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory
}

@Singleton
internal class MacMediaRepository @Inject constructor(@ApplicationContext context: Context) {
    private val store = AtomicFile(File(context.noBackupFilesDir, "mac-media.json"))
    private val connection = MutableStateFlow(restore())
    val saved get() = connection.value

    private fun restore() = runCatching {
        val json = JSONObject(store.readFully().decodeToString())
        val endpoint = MacEndpoint(json.getString("host"), json.getInt("port"), json.getString("pin"))
        MacConnection(endpoint, json.getString("token"), json.getString("name"), json.getString("folder"),
            pinnedSocketFactory(endpoint.pin))
    }.getOrNull()

    suspend fun pair(offer: MacPairing) = withContext(Dispatchers.IO) {
        val endpoint = offer.endpoint
        val tls = pinnedSocketFactory(endpoint.pin)
        val response = post(endpoint, tls, "/v1/pair", JSONObject().put("code", offer.code))
        savePairing(endpoint, tls, response)
    }

    suspend fun pair(mac: NearbyMac, code: String) = withContext(Dispatchers.IO) {
        val endpoint = mac.endpoint
        val tls = pinnedSocketFactory(endpoint.pin)
        val exchange = MacCodePairing(code, endpoint.pin)
        val start = post(endpoint, tls, "/v1/code/start", JSONObject().put("publicKey", exchange.publicKey))
        val challenge = start.getString("challenge")
        val proofs = exchange.proofs(start.getString("salt"), challenge, start.getString("publicKey"))
        val finish = post(endpoint, tls, "/v1/code/finish", JSONObject().put("challenge", challenge).put("proof", proofs.client))
        if (!proofs.authenticates(finish.getString("proof"))) throw MacMediaError("Couldn’t verify this Mac. Check its pairing code.")
        savePairing(endpoint, tls, finish)
    }

    private fun post(endpoint: MacEndpoint, tls: SSLSocketFactory, route: String, body: JSONObject): JSONObject {
        val request = connect(endpoint, tls, route)
        val payload = body.toString().encodeToByteArray()
        return try {
            request.requestMethod = "POST"
            request.doOutput = true
            request.setRequestProperty("Content-Type", "application/json")
            request.setFixedLengthStreamingMode(payload.size)
            request.outputStream.use { it.write(payload) }
            if (request.responseCode == 403) {
                throw MacMediaError("Pairing failed. Check the code, or open Start Aura Share on the Mac for a fresh one.")
            }
            request.readJson()
        } finally {
            request.disconnect()
        }
    }

    private fun savePairing(endpoint: MacEndpoint, tls: SSLSocketFactory, body: JSONObject) {
        val token = body.getString("token")
        require(token.matches(Regex("[A-Za-z0-9_-]{43}")))
        save(MacConnection(endpoint, token, body.getString("name"), body.getString("folder"), tls))
    }

    private fun save(paired: MacConnection) {
        val endpoint = paired.endpoint
        val bytes = JSONObject().put("host", endpoint.host).put("port", endpoint.port).put("pin", endpoint.pin)
            .put("token", paired.token).put("name", paired.name).put("folder", paired.folder).toString().encodeToByteArray()
        val file = store.startWrite()
        try {
            file.write(bytes)
            store.finishWrite(file)
        } catch (failure: IOException) {
            store.failWrite(file)
            throw failure
        }
        connection.value = paired
    }

    suspend fun list(path: List<String>, shareId: String? = null, discovered: MacEndpoint? = null): MacFolder =
        withContext(Dispatchers.IO) {
            val current = saved ?: throw MacMediaError("Pair with a Mac first.")
            val server = discovered?.takeIf { it.pin == current.endpoint.pin }?.let { current.copy(endpoint = it) } ?: current
            val folder = if (shareId == null && path.isEmpty()) {
                server.readFolder("/v1/shares", "", null) ?: server.readFolder("/v1/list", "", null)
            } else server.readFolder("/v1/list", path.joinToString("/"), shareId)
            if (folder == null) throw MacMediaError("This folder is no longer available.")
            val updated = server.copy(folder = folder.name)
            if (updated != current) save(updated)
            folder
        }

    private fun MacConnection.readFolder(route: String, path: String, shareId: String?): MacFolder? {
        val request = open(route, path, shareId)
        try {
            if (request.responseCode == 401) throw MacPairingRequired(endpoint)
            if (request.responseCode == 404) return null
            val body = request.readJson()
            val folderName = body.optString("folder", folder)
            val entries = body.getJSONArray("items")
            val items = buildList {
                for (index in 0 until entries.length()) {
                    val entry = entries.getJSONObject(index)
                    val name = entry.getString("name")
                    val kind = MacItemKind.entries.firstOrNull { it.name.equals(entry.getString("kind"), ignoreCase = true) }
                    val id = entry.optString("id").takeIf { shareIdPattern.matches(it) }
                    if (kind == null || name.isEmpty() || '/' in name || (route != "/v1/shares" && name.startsWith('.'))) continue
                    if (route == "/v1/shares" && (kind != MacItemKind.FOLDER || id == null)) continue
                    add(MacItem(name, kind, id.takeIf { route == "/v1/shares" }, entry.optLong("bytes", -1)))
                }
            }
            return MacFolder(folderName, items)
        } finally {
            request.disconnect()
        }
    }

    fun streamUri(path: List<String>, shareId: String? = null): Uri? = saved?.let { server ->
        Uri.Builder().scheme("aura-mac").authority(server.endpoint.pin).apply {
            if (shareId != null) appendPath(SHARE_SEGMENT).appendPath(shareId)
            path.forEach { appendPath(it) }
        }.build()
    }

    fun stream(uri: Uri): HttpsURLConnection {
        val server = saved ?: throw IOException("Mac is disconnected")
        val segments = uri.pathSegments
        if (uri.encodedAuthority != server.endpoint.pin || uri.query != null ||
            uri.fragment != null || segments.isEmpty()) throw IOException("Mac media session changed")
        if (segments.first() != SHARE_SEGMENT) return server.open("/v1/media", segments.joinToString("/"))
        val id = segments.getOrNull(1)?.takeIf { shareIdPattern.matches(it) }
            ?: throw IOException("Invalid Mac share")
        if (segments.size < 3) throw IOException("Missing Mac media path")
        return server.open("/v1/media", segments.drop(2).joinToString("/"), id)
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        connection.value = null
        store.delete()
    }
}

private fun HttpsURLConnection.readJson(): JSONObject {
    if (responseCode != 200) throw IOException("Mac returned HTTP $responseCode")
    return inputStream.use { input ->
        val data = input.readNBytes(2_000_001)
        if (data.size > 2_000_000) throw MacMediaError("This folder is too large to browse.")
        JSONObject(data.decodeToString())
    }
}

internal class MacMediaError(message: String) : IOException(message)

internal class MacPairingRequired(val endpoint: MacEndpoint) : IOException("This Aura must pair with the Mac again.")
