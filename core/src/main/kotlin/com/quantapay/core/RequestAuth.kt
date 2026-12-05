package com.quantapay.core

import com.quantapay.core.crypto.MlDsa
import com.quantapay.core.crypto.Sha3
import com.quantapay.core.crypto.SigningKey
import java.util.Base64

/**
 * Signs online API calls with the account key. The server checks the signature against
 * the public key it stored at registration, so there are no passwords or bearer tokens.
 */
object RequestAuth {
    const val HEADER_ACCOUNT = "X-QP-Account"
    const val HEADER_TIME = "X-QP-Time"
    const val HEADER_SIGNATURE = "X-QP-Signature"

    const val MAX_CLOCK_SKEW_SECONDS = 300L

    fun canonical(method: String, path: String, timestamp: Long, body: ByteArray): ByteArray =
        "${method.uppercase()}\n$path\n$timestamp\n${Sha3.hash(body).toHex()}".toByteArray()

    fun headers(key: SigningKey, method: String, path: String, body: ByteArray, nowSeconds: Long): Map<String, String> {
        val sig = key.sign(canonical(method, path, nowSeconds, body))
        return mapOf(
            HEADER_ACCOUNT to key.id.toHex(),
            HEADER_TIME to nowSeconds.toString(),
            HEADER_SIGNATURE to Base64.getEncoder().encodeToString(sig),
        )
    }

    fun verify(publicKey: ByteArray, method: String, path: String, timestamp: Long, body: ByteArray, signatureB64: String): Boolean {
        val sig = runCatching { Base64.getDecoder().decode(signatureB64) }.getOrNull() ?: return false
        return MlDsa.verify(publicKey, canonical(method, path, timestamp, body), sig)
    }
}
