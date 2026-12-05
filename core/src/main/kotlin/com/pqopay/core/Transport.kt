package com.pqopay.core

import com.pqopay.core.crypto.MlDsa
import com.pqopay.core.crypto.SigningKey

/**
 * The server's encryption key, vouched for by the issuer. Wallets pin the issuer key, so
 * checking this signature is what stops a fake server from handing out its own key and
 * reading everyone's traffic.
 */
object TransportKey {
    private val TAG = "PQO-TRANSPORT-1".toByteArray()

    fun sign(issuer: SigningKey, transportPublicKey: ByteArray): ByteArray = issuer.sign(TAG + transportPublicKey)

    fun verify(issuerPublicKey: ByteArray, transportPublicKey: ByteArray, signature: ByteArray) =
        MlDsa.verify(issuerPublicKey, TAG + transportPublicKey, signature)
}

/**
 * Binds an account's encryption key to its signing key at registration, so nobody can
 * register someone else's signing key with an encryption key they control.
 */
object AccountKeys {
    private val TAG = "PQO-ACCOUNT-KEM-1".toByteArray()

    fun proof(signing: SigningKey, kemPublicKey: ByteArray): ByteArray = signing.sign(TAG + kemPublicKey)

    fun verify(signingPublicKey: ByteArray, kemPublicKey: ByteArray, proof: ByteArray) =
        MlDsa.verify(signingPublicKey, TAG + kemPublicKey, proof)
}

/** Associated-data labels for [com.pqopay.core.crypto.SealedBox], one per kind of message. */
object Sealed {
    const val LOAD_REQUEST = "pqo/load"
    const val SYNC_REQUEST = "pqo/sync"
    const val REFRESH_REQUEST = "pqo/refresh"
    const val RESPONSE = "pqo/response"
    const val CONTENT_TYPE = "application/x-pqo-sealed"
}
