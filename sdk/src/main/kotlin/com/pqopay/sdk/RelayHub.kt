package com.pqopay.sdk

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.pqopay.core.Sealed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

/**
 * Hands [PqoPay.relayPacket] to a PQRelay field hub: an ESP32 with its own Wi-Fi and no
 * internet, which stores the packet and forwards it (hub to gateway to server) on its
 * own. See hardware/docs/APP_INTEGRATION.md.
 *
 * The hub's network has no internet, so Android would route traffic over mobile data
 * instead. Requests are sent through the Wi-Fi network itself. The packet is already
 * sealed with ML-KEM, so the hub's plain HTTP exposes nothing; the app still has to allow
 * cleartext to [address] in its network security config.
 *
 * Accepted means queued on the hub, not yet on the server. The phone keeps its bonds
 * queued and finds out at its next online [PqoPay.sync]; the server ignores repeats.
 */
class RelayHub(context: Context, private val address: String = DEFAULT_ADDRESS) {
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    class Queued(val bytes: Int, val waitingOnHub: Int?)

    class NotAHubException(message: String) : IOException(message)

    suspend fun send(packet: ByteArray): Queued = onHubWifi { net ->
        require(packet.size <= MAX_PACKET) { "packet is ${packet.size} bytes, the hub takes at most $MAX_PACKET" }
        val (status, body) = http(net, "POST", "/v1/sync", packet)
        when (status) {
            202, 200 -> Queued(runCatching { JSONObject(body).getInt("bytes") }.getOrDefault(packet.size), waiting(net))
            413 -> throw IOException("the packet is too big for the hub")
            507 -> throw IOException("the hub's storage is full, try another hub")
            else -> throw IOException("the hub said HTTP $status")
        }
    }

    /** How many packets the hub is still holding for the server. */
    suspend fun waiting(): Int? = onHubWifi { waiting(it) }

    private fun waiting(net: Network): Int? {
        val (status, body) = http(net, "GET", "/status", null)
        if (status != 200) return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (!json.has("hub")) throw NotAHubException("this Wi-Fi isn't a relay hub")
        return json.optInt("queued")
    }

    /** Finds the Wi-Fi network (internet or not) and runs [block] against it. */
    private suspend fun <T> onHubWifi(block: (Network) -> T): T {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        var callback: ConnectivityManager.NetworkCallback? = null
        try {
            val network = withTimeout(8_000) {
                suspendCancellableCoroutine { cont ->
                    val cb = object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            if (cont.isActive) cont.resume(network)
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
            throw NotAHubException("not connected to Wi-Fi; join the relay hub's network")
        } finally {
            callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        }
    }

    private fun http(net: Network, method: String, path: String, body: ByteArray?): Pair<Int, String> {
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
            val text = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.use { it.readBytes().decodeToString() }.orEmpty()
            return status to text
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        /** The field hub's own access point. */
        const val DEFAULT_ADDRESS = "http://192.168.4.1"
        const val MAX_PACKET = 256 * 1024
    }
}
