package com.quantapay.core

import com.quantapay.core.crypto.MlDsa
import com.quantapay.core.crypto.Sha3
import com.quantapay.core.crypto.SigningKey

/**
 * Everything a wallet has sent or received since it last talked to the server, signed by
 * the account key. Relays forward these as opaque bytes; the signature is what lets the
 * server trust a batch that arrived via a stranger's ESP32.
 */
class SyncBatch(
    val accountKey: ByteArray,
    val createdAt: Long,
    val chains: List<BondChain>,
    val signature: ByteArray,
) {
    val account: Bytes get() = Sha3.hash(accountKey)

    fun verifySignature() = MlDsa.verify(accountKey, body(accountKey, createdAt, chains), signature)

    fun encode(): ByteArray = ByteWriter()
        .raw(body(accountKey, createdAt, chains))
        .raw(signature)
        .toByteArray()

    companion object {
        private const val VERSION = 1
        private val TAG = "QPAY-SYNC-1".toByteArray()
        const val MAX_CHAINS = 500

        fun create(key: SigningKey, chains: List<BondChain>, nowSeconds: Long): SyncBatch {
            require(chains.size <= MAX_CHAINS) { "too many chains in one batch" }
            val pub = key.publicKey
            return SyncBatch(pub, nowSeconds, chains, key.sign(body(pub, nowSeconds, chains)))
        }

        fun decode(bytes: ByteArray): SyncBatch {
            val r = ByteReader(bytes)
            if (r.u8() != VERSION) throw MalformedDataException("unknown sync version")
            if (!r.raw(TAG.size).contentEquals(TAG)) throw MalformedDataException("not a sync batch")
            val key = r.raw(MlDsa.PUBLIC_KEY_SIZE)
            val createdAt = r.i64()
            val n = r.u16()
            if (n > MAX_CHAINS) throw MalformedDataException("too many chains")
            val chains = List(n) { BondChain.decode(r.blob()) }
            val sig = r.raw(MlDsa.SIGNATURE_SIZE)
            r.expectEnd()
            return SyncBatch(key, createdAt, chains, sig)
        }

        private fun body(key: ByteArray, createdAt: Long, chains: List<BondChain>): ByteArray {
            val w = ByteWriter().u8(VERSION).raw(TAG).raw(key).i64(createdAt).u16(chains.size)
            chains.forEach { w.blob(it.encode()) }
            return w.toByteArray()
        }
    }
}
