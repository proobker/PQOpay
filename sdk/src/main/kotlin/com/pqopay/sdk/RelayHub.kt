package com.pqopay.sdk

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.PatternMatcher
import com.pqopay.core.Sealed
import com.pqopay.core.toHex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class RelayHub(
    context: Context,
    private val join: Join? = null,
    private val address: String = DEFAULT_ADDRESS,
) {
    class Join(val ssidPrefix: String, val passphrase: String)

    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    class Queued(val bytes: Int, val waitingOnHub: Int?)

    class Delivery(val queued: Queued?, val receipts: List<ByteArray>, val hubSupportsReceipts: Boolean)

    class NotAHubException(message: String) : IOException(message)

    suspend fun deliver(
        packet: ByteArray?,
        awaiting: List<ByteArray>,
        waitMs: Long = RECEIPT_WAIT_MS,
        onQueued: (Queued) -> Unit = {},
    ): Delivery = onHubWifi { net ->
        val status = status(net)
        val queued = packet?.let { post(net, it).also(onQueued) }
        val supports = status?.optBoolean("receipts") == true
        if (!supports) return@onHubWifi Delivery(queued, emptyList(), false)

        val found = ArrayList<ByteArray>()
        val left = awaiting.map { it.toHex() }.toMutableSet()
        val end = System.currentTimeMillis() + waitMs
        while (left.isNotEmpty()) {
            for (hash in left.toList()) {
                val (code, bytes) = runCatching { httpBytes(net, "GET", "/v1/receipt/$hash") }
                    .getOrElse { 0 to ByteArray(0) }
                if (code == 200 && bytes.isNotEmpty()) {
                    found += bytes
                    left -= hash
                }
            }
            if (left.isEmpty() || System.currentTimeMillis() >= end) break
            Thread.sleep(RECEIPT_POLL_MS)
        }
        Delivery(queued, found, true)
    }

    private fun post(net: Network, packet: ByteArray): Queued {
        require(packet.size <= MAX_PACKET) { "packet is ${packet.size} bytes, the hub takes at most $MAX_PACKET" }
        val (status, body) = http(net, "POST", "/v1/sync", packet)
        return when (status) {
            202, 200 -> Queued(runCatching { JSONObject(body).getInt("bytes") }.getOrDefault(packet.size), waiting(net))
            413 -> throw IOException("the packet is too big for the hub")
            507 -> throw IOException("the hub's storage is full, try another hub")
            else -> throw IOException("the hub said HTTP $status")
        }
    }

    private fun status(net: Network): JSONObject? {
        val (status, body) = http(net, "GET", "/status", null)
        if (status != 200) return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (!json.has("hub")) throw NotAHubException("this Wi-Fi isn't a relay hub")
        return json
    }

    private fun waiting(net: Network): Int? = status(net)?.optInt("queued")

    // Hubs have no internet, so requests are bound to the hub's Wi-Fi network rather than the default route.
    private suspend fun <T> onHubWifi(block: (Network) -> T): T {
        val current = runCatching { onWifi(wifiRequest(null), CURRENT_WIFI_WAIT_MS, block) }
        current.getOrNull()?.let { return it }
        val failure = current.exceptionOrNull()!!
        if (failure !is NotAHubException || join == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw failure

        val spec = WifiNetworkSpecifier.Builder()
            .setSsidPattern(PatternMatcher(join.ssidPrefix, PatternMatcher.PATTERN_PREFIX))
            .setWpa2Passphrase(join.passphrase)
            .build()
        return try {
            onWifi(wifiRequest(spec), JOIN_WAIT_MS, block)
        } catch (e: NotAHubException) {
            throw NotAHubException("no relay hub found nearby (or the connect prompt was declined)")
        }
    }

    private fun wifiRequest(spec: android.net.NetworkSpecifier?): NetworkRequest =
        NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .apply { if (spec != null) setNetworkSpecifier(spec) }
            .build()

    private suspend fun <T> onWifi(request: NetworkRequest, waitMs: Long, block: (Network) -> T): T {
        var callback: ConnectivityManager.NetworkCallback? = null
        try {
            val network = withTimeout(waitMs) {
                suspendCancellableCoroutine { cont ->
                    val cb = object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            if (cont.isActive) cont.resume(network)
                        }

                        override fun onUnavailable() {
                            if (cont.isActive) cont.resumeWithException(NotAHubException("no relay hub Wi-Fi"))
                        }
                    }
                    callback = cb
                    connectivity.requestNetwork(request, cb)
                }
            }
            return withContext(Dispatchers.IO) {
                try {
                    block(network)
                } catch (e: java.net.ConnectException) {
                    throw NotAHubException("no relay hub on this Wi-Fi")
                } catch (e: java.net.SocketTimeoutException) {
                    throw NotAHubException("no relay hub on this Wi-Fi")
                }
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw NotAHubException("not on a relay hub's Wi-Fi")
        } finally {
            callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        }
    }

    private fun http(net: Network, method: String, path: String, body: ByteArray?): Pair<Int, String> =
        httpBytes(net, method, path, body).let { (s, b) -> s to b.decodeToString() }

    private fun httpBytes(net: Network, method: String, path: String, body: ByteArray? = null): Pair<Int, ByteArray> {
        val conn = net.openConnection(URL(address.trimEnd('/') + path)) as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 4_000
            conn.readTimeout = 15_000
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", Sealed.CONTENT_TYPE)
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            val status = conn.responseCode
            val bytes = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.use { it.readBytes() } ?: ByteArray(0)
            return status to bytes
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val DEFAULT_ADDRESS = "http://192.168.4.1"
        const val MAX_PACKET = 256 * 1024
        const val HUB_SSID_PREFIX = "PQRelay-"

        private const val CURRENT_WIFI_WAIT_MS = 3_000L
        private const val JOIN_WAIT_MS = 60_000L
        const val RECEIPT_WAIT_MS = 45_000L
        private const val RECEIPT_POLL_MS = 2_000L
    }
}
