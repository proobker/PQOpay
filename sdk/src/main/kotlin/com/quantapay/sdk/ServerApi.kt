package com.quantapay.sdk

import com.quantapay.core.BondChain
import com.quantapay.core.RequestAuth
import com.quantapay.core.crypto.SigningKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

class ServerException(val status: Int, message: String) : IOException(message)

/** Thin HTTP client for the QuantaPay server. No dependencies beyond the platform. */
internal class ServerApi(private val baseUrl: String) {

    class Issuer(val publicKey: ByteArray, val currency: String)

    class SyncResult(val accepted: Int, val rejected: List<String>, val doubleSpends: List<String>)

    suspend fun issuer(): Issuer {
        val json = JSONObject(call("GET", "/v1/issuer").decodeToString())
        return Issuer(b64d.decode(json.getString("publicKey")), json.getString("currency"))
    }

    suspend fun register(key: SigningKey) {
        val body = JSONObject().put("publicKey", b64.encodeToString(key.publicKey)).toString()
        call("POST", "/v1/accounts", body.toByteArray(), contentType = JSON)
    }

    suspend fun load(key: SigningKey, amount: Long, paymentToken: String): List<BondChain> {
        val body = JSONObject().put("amount", amount).put("paymentToken", paymentToken).toString().toByteArray()
        val headers = RequestAuth.headers(key, "POST", "/v1/load", body, nowSeconds())
        return bonds(call("POST", "/v1/load", body, JSON, headers))
    }

    suspend fun sync(batch: ByteArray): SyncResult {
        val json = JSONObject(call("POST", "/v1/sync", batch, OCTETS).decodeToString())
        return SyncResult(
            accepted = json.getInt("accepted"),
            rejected = json.getJSONArray("rejected").strings(),
            doubleSpends = json.getJSONArray("doubleSpends").strings(),
        )
    }

    suspend fun refresh(batch: ByteArray): List<BondChain> = bonds(call("POST", "/v1/refresh", batch, OCTETS))

    private fun bonds(response: ByteArray): List<BondChain> =
        JSONObject(response.decodeToString()).getJSONArray("bonds").strings()
            .map { BondChain.decode(b64d.decode(it)) }

    private suspend fun call(
        method: String,
        path: String,
        body: ByteArray? = null,
        contentType: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): ByteArray = withContext(Dispatchers.IO) {
        val conn = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", contentType)
                conn.outputStream.use { it.write(body) }
            }
            val status = conn.responseCode
            if (status !in 200..299) {
                val err = conn.errorStream?.use { it.readBytes().decodeToString() }.orEmpty()
                val msg = runCatching { JSONObject(err).getString("error") }.getOrDefault(err.ifEmpty { "HTTP $status" })
                throw ServerException(status, msg)
            }
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun org.json.JSONArray.strings() = List(length()) { getString(it) }

    private companion object {
        const val JSON = "application/json"
        const val OCTETS = "application/octet-stream"
        val b64: Base64.Encoder = Base64.getEncoder()
        val b64d: Base64.Decoder = Base64.getDecoder()
    }
}

internal fun nowSeconds() = System.currentTimeMillis() / 1000
