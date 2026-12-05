package com.pqopay.core

import com.pqopay.core.crypto.MlDsa
import com.pqopay.core.crypto.Sha3
import com.pqopay.core.crypto.SigningKey

class SyncReceipt(
    val packetHash: Bytes,
    val account: Bytes,
    val at: Long,
    val accepted: Int,
    val alreadyKnown: Int,
    val rejected: Int,
    val doubleSpends: List<Bytes>,
    val signature: ByteArray,
) {
    fun verify(issuerPublicKey: ByteArray): Boolean =
        MlDsa.verify(issuerPublicKey, body(packetHash, account, at, accepted, alreadyKnown, rejected, doubleSpends), signature)

    fun encode(): ByteArray = ByteWriter()
        .raw(body(packetHash, account, at, accepted, alreadyKnown, rejected, doubleSpends))
        .raw(signature)
        .toByteArray()

    companion object {
        private const val VERSION = 1
        private val TAG = "PQO-RECEIPT-1".toByteArray()
        const val HASH_SIZE = 32
        val HASH_OFFSET = 1 + TAG.size
        private const val MAX_IDS = SyncBatch.MAX_CHAINS

        fun packetHash(packet: ByteArray): Bytes = Sha3.hash(packet)

        fun sign(
            issuer: SigningKey,
            packet: ByteArray,
            account: Bytes,
            at: Long,
            accepted: Int,
            alreadyKnown: Int,
            rejected: Int,
            doubleSpends: List<Bytes>,
        ): SyncReceipt {
            val hash = packetHash(packet)
            val sig = issuer.sign(body(hash, account, at, accepted, alreadyKnown, rejected, doubleSpends))
            return SyncReceipt(hash, account, at, accepted, alreadyKnown, rejected, doubleSpends, sig)
        }

        fun decode(bytes: ByteArray): SyncReceipt {
            val r = ByteReader(bytes)
            if (r.u8() != VERSION) throw MalformedDataException("unknown receipt version")
            if (!r.raw(TAG.size).contentEquals(TAG)) throw MalformedDataException("not a sync receipt")
            val hash = r.bytes(HASH_SIZE)
            val account = r.bytes(HASH_SIZE)
            val at = r.i64()
            val accepted = r.u16()
            val known = r.u16()
            val rejected = r.u16()
            val n = r.u16()
            if (n > MAX_IDS) throw MalformedDataException("too many bond ids")
            val ids = List(n) { r.bytes(Bond.ID_SIZE) }
            val sig = r.raw(MlDsa.SIGNATURE_SIZE)
            r.expectEnd()
            return SyncReceipt(hash, account, at, accepted, known, rejected, ids, sig)
        }

        private fun body(
            hash: Bytes, account: Bytes, at: Long, accepted: Int, known: Int, rejected: Int, ids: List<Bytes>,
        ): ByteArray {
            require(hash.size == HASH_SIZE && account.size == HASH_SIZE) { "hash and account are 32 bytes" }
            val w = ByteWriter().u8(VERSION).raw(TAG).raw(hash).raw(account).i64(at)
                .u16(minOf(accepted, 0xffff)).u16(minOf(known, 0xffff)).u16(minOf(rejected, 0xffff)).u16(ids.size)
            ids.forEach { require(it.size == Bond.ID_SIZE) { "bond ids are ${Bond.ID_SIZE} bytes" }; w.raw(it) }
            return w.toByteArray()
        }
    }
}
