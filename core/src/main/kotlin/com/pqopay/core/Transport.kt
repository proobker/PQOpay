package com.pqopay.core

import com.pqopay.core.crypto.MlDsa
import com.pqopay.core.crypto.SigningKey

object TransportKey {
    private val TAG = "PQO-TRANSPORT-1".toByteArray()

    fun sign(issuer: SigningKey, transportPublicKey: ByteArray): ByteArray = issuer.sign(TAG + transportPublicKey)

    fun verify(issuerPublicKey: ByteArray, transportPublicKey: ByteArray, signature: ByteArray) =
        MlDsa.verify(issuerPublicKey, TAG + transportPublicKey, signature)
}

object AccountKeys {
    private val TAG = "PQO-ACCOUNT-KEM-1".toByteArray()

    fun proof(signing: SigningKey, kemPublicKey: ByteArray): ByteArray = signing.sign(TAG + kemPublicKey)

    fun verify(signingPublicKey: ByteArray, kemPublicKey: ByteArray, proof: ByteArray) =
        MlDsa.verify(signingPublicKey, TAG + kemPublicKey, proof)
}

object Sealed {
    const val LOAD_REQUEST = "pqo/load"
    const val SYNC_REQUEST = "pqo/sync"
    const val REFRESH_REQUEST = "pqo/refresh"
    const val RESPONSE = "pqo/response"
    const val CONTENT_TYPE = "application/x-pqo-sealed"
}
