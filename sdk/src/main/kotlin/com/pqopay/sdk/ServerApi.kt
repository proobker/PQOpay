package com.pqopay.sdk

import com.pqopay.core.AccountKeys
import com.pqopay.core.BondChain
import com.pqopay.core.Bytes
import com.pqopay.core.RequestAuth
import com.pqopay.core.Sealed
import com.pqopay.core.crypto.KemKey
import com.pqopay.core.crypto.SealedBox
import com.pqopay.core.crypto.SigningKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

class ServerException(val status: Int, message: String) : IOException(message)

/**
 * Thin HTTP client for the PQOpay server. Request bodies are sealed to the server's
 * transport key and replies come back sealed to this wallet's [KemKey].
 */
internal class ServerApi(private val baseUrl: String) {

    class Issuer(val publicKey: ByteArray, val transportKey: ByteArray, val transportKeySignature: ByteArray, val currency: String)

    class SyncResult(val accepted: Int, val rejected: List<String>, val doubleSpends: List<String>)

    class RefreshResult(val fresh: List<BondChain>, val retired: List<Bytes>)

    suspend fun issuer(): Issuer {
        val json = JSONObject(call("GET", "/v1/issuer").decodeToString())
        return Issuer(
            publicKey = b64d.decode(json.getString("publicKey")),
            transportKey = b64d.decode(json.getString("transportKey")),
            transportKeySignature = b64d.decode(json.getString("transportKeySignature")),
            currency = json.getString("currency"),
        )
    }

    suspend fun register(key: SigningKey, kem: KemKey) {
        val kemPublic = kem.publicKey
        val body = JSONObject()
            .put("publicKey", b64.encodeToString(key.publicKey))
            .put("kemPublicKey", b64.encodeToString(kemPublic))
            .put("proof", b64.encodeToString(AccountKeys.proof(key, kemPublic)))
            .toString()
        call("POST", "/v1/accounts", body.toByteArray(), contentType = JSON)
    }

    suspend fun load(key: SigningKey, kem: KemKey, serverKey: ByteArray, amount: Long, paymentToken: String): List<BondChain> {
        val plain = JSONObject().put("amount", amount).put("paymentToken", paymentToken).toString().toByteArray()
        val sealed = SealedBox.seal(serverKey, plain, Sealed.LOAD_REQUEST)
        val headers = RequestAuth.headers(key, "POST", "/v1/load", sealed, nowSeconds())
        return bonds(opened(kem, call("POST", "/v1/load", sealed, Sealed.CONTENT_TYPE, headers)))
    }

    /** [sealedBatch] is a SyncBatch already sealed with [Sealed.SYNC_REQUEST]. */
    suspend fun sync(kem: KemKey, sealedBatch: ByteArray): SyncResult {
        val json = opened(kem, call("POST", "/v1/sync", sealedBatch, Sealed.CONTENT_TYPE))
        return SyncResult(
            accepted = json.getInt("accepted"),
            rejected = json.getJSONArray("rejected").strings(),
            doubleSpends = json.getJSONArray("doubleSpends").strings(),
        )
    }

    /** [sealedBatch] is a SyncBatch already sealed with [Sealed.REFRESH_REQUEST]. */
    suspend fun refresh(kem: KemKey, sealedBatch: ByteArray): RefreshResult {
        val json = opened(kem, call("POST", "/v1/refresh", sealedBatch, Sealed.CONTENT_TYPE))
        return RefreshResult(bonds(json), json.getJSONArray("retired").strings().map(Bytes::fromHex))
    }

    private fun opened(kem: KemKey, response: ByteArray) = JSONObject(kem.open(response, Sealed.RESPONSE).decodeToString())

    private fun bonds(json: JSONObject): List<BondChain> =
        json.getJSONArray("bonds").strings().map { BondChain.decode(b64d.decode(it)) }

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
        val b64: Base64.Encoder = Base64.getEncoder()
        val b64d: Base64.Decoder = Base64.getDecoder()
    }
}

internal fun nowSeconds() = System.currentTimeMillis() / 1000
