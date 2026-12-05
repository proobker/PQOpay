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

/**
 * Hands [PqoPay.relayPacket] to a PQRelay field hub: an ESP32 with its own Wi-Fi and no
 * internet, which stores the packet and forwards it (hub to gateway to server) on its
 * own. See hardware/docs/APP_INTEGRATION.md.
 *
 * The hub's network has no internet, so Android would route traffic over mobile data
 * instead. Requests are sent through the Wi-Fi network itself: the one the phone is on if
 * that's a hub, otherwise (Android 10+, with [join] set) Android is asked to connect to a
 * nearby hub just for this app. The system shows a one-tap prompt for that, the phone's
 * own Wi-Fi and data are left alone, and the hub is dropped again once the packet is sent. The packet is already
 * sealed with ML-KEM, so the hub's plain HTTP exposes nothing; the app still has to allow
 * cleartext to [address] in its network security config.
 *
 * Accepted means queued on the hub, not yet on the server. The phone keeps its bonds
 * queued and finds out at its next online [PqoPay.sync]; the server ignores repeats.
 */
class RelayHub(
    context: Context,
    /** Hubs to join on their own, if the phone isn't already on one: SSID prefix and WPA2 key. */
    private val join: Join? = null,
    private val address: String = DEFAULT_ADDRESS,
) {
    class Join(val ssidPrefix: String, val passphrase: String)

    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    class Queued(val bytes: Int, val waitingOnHub: Int?)

    /** What came of [deliver]: the hand-off, plus any server receipts the hub had for us. */
    class Delivery(val queued: Queued?, val receipts: List<ByteArray>, val hubSupportsReceipts: Boolean)

    class NotAHubException(message: String) : IOException(message)

    suspend fun send(packet: ByteArray): Queued = onHubWifi { net -> post(net, packet) }

    /**
     * Hands [packet] (if any) to the hub, then, while still on its Wi-Fi, asks for server
     * receipts for [awaiting] packet hashes (earlier ones and this one) for up to [waitMs].
     * Stops early once every hash is answered. Hubs whose firmware doesn't keep receipts
     * (no `"receipts":true` in /status) are left straight after the hand-off.
     * [onQueued] runs as soon as the hub has stored the packet, so the UI can say so.
     */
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
                // A failed poll mustn't turn a successful hand-off into an error.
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

    /** The hub's /status JSON; throws [NotAHubException] if this Wi-Fi isn't a hub. */
    private fun status(net: Network): JSONObject? {
        val (status, body) = http(net, "GET", "/status", null)
        if (status != 200) return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (!json.has("hub")) throw NotAHubException("this Wi-Fi isn't a relay hub")
        return json
    }

    /** How many packets the hub is still holding for the server. */
    suspend fun waiting(): Int? = onHubWifi { waiting(it) }

    private fun waiting(net: Network): Int? = status(net)?.optInt("queued")

    /**
     * Runs [block] on a hub's Wi-Fi: the current one if it is a hub, otherwise one Android
     * connects to for us.
     */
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

    /** Waits for a Wi-Fi network matching [request] and runs [block] on it. */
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
        /** The field hub's own access point. */
        const val DEFAULT_ADDRESS = "http://192.168.4.1"
        const val MAX_PACKET = 256 * 1024
        /** Field hubs are named PQRelay-Hub1, PQRelay-Hub2, ... */
        const val HUB_SSID_PREFIX = "PQRelay-"

        private const val CURRENT_WIFI_WAIT_MS = 3_000L
        /** Scanning, the user's tap on the prompt and the WPA2 handshake. */
        private const val JOIN_WAIT_MS = 60_000L
        /** The gateway delivered within ~20 s in testing; wait a little longer than that. */
        const val RECEIPT_WAIT_MS = 45_000L
        private const val RECEIPT_POLL_MS = 2_000L
    }
}
