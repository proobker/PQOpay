package com.pqopay.sdk

import com.pqopay.core.BondChain
import com.pqopay.core.ByteReader
import com.pqopay.core.ByteWriter
import com.pqopay.core.Bytes
import com.pqopay.core.MalformedDataException
import com.pqopay.core.crypto.KemKey

/**
 * Everything the wallet keeps on disk.
 *
 * [seenHops] remembers, per bond, the longest chain this wallet has ever held. A bond can
 * legitimately come back to us later, but only with more hops than when it left; anything
 * else is a replayed or double-spent payment.
 */
internal class WalletState(
    val seed: ByteArray,
    val kemSeed: ByteArray,
    var issuerKey: ByteArray? = null,
    var transportKey: ByteArray? = null,
    var currency: String = "USD",
    var registered: Boolean = false,
    val held: MutableMap<Bytes, BondChain> = LinkedHashMap(),
    val unsynced: MutableMap<Bytes, BondChain> = LinkedHashMap(),
    val seenHops: MutableMap<Bytes, Int> = HashMap(),
    var lastPayment: ByteArray? = null,
    var lastPaymentId: Long = 0,
) {
    fun encode(): ByteArray {
        val w = ByteWriter(4096)
            .u8(VERSION)
            .raw(seed)
            .raw(kemSeed)
            .blob(issuerKey ?: ByteArray(0))
            .blob(transportKey ?: ByteArray(0))
            .ascii(currency, 3)
            .u8(if (registered) 1 else 0)

        fun chains(m: Map<Bytes, BondChain>) {
            w.u32(m.size.toLong())
            m.values.forEach { w.blob(it.encode()) }
        }
        chains(held)
        chains(unsynced)

        w.u32(seenHops.size.toLong())
        seenHops.forEach { (id, hops) -> w.raw(id).u8(hops) }

        w.blob(lastPayment ?: ByteArray(0)).i64(lastPaymentId)
        return w.toByteArray()
    }

    companion object {
        private const val VERSION = 2

        fun decode(bytes: ByteArray): WalletState {
            val r = ByteReader(bytes)
            if (r.u8() != VERSION) throw MalformedDataException("unknown wallet version")
            val state = WalletState(
                seed = r.raw(32),
                kemSeed = r.raw(KemKey.SEED_SIZE),
                issuerKey = r.blob().takeIf { it.isNotEmpty() },
                transportKey = r.blob().takeIf { it.isNotEmpty() },
                currency = r.ascii(3),
                registered = r.u8() == 1,
            )
            repeat(r.u32().toInt()) { BondChain.decode(r.blob()).let { state.held[it.id] = it } }
            repeat(r.u32().toInt()) { BondChain.decode(r.blob()).let { state.unsynced[it.id] = it } }
            repeat(r.u32().toInt()) { state.seenHops[r.bytes(16)] = r.u8() }
            state.lastPayment = r.blob().takeIf { it.isNotEmpty() }
            state.lastPaymentId = r.i64()
            r.expectEnd()
            return state
        }
    }
}
