package com.pqopay.sdk

import com.pqopay.core.Bond
import com.pqopay.core.BondChain
import com.pqopay.core.ByteReader
import com.pqopay.core.ByteWriter
import com.pqopay.core.Bytes
import com.pqopay.core.SyncReceipt

/**
 * Packets handed to relays that the server hasn't answered yet: for each, its hash and
 * which bonds (at which hop count) it reported. A receipt for the hash clears exactly
 * those. Old entries are dropped, since an online sync settles them anyway.
 */
internal class RelayedPackets private constructor(
    private val entries: LinkedHashMap<Bytes, Entry>,
) {
    class Entry(val at: Long, val chains: Map<Bytes, Int>)

    fun add(hash: Bytes, chains: List<BondChain>, now: Long) {
        entries[hash] = Entry(now, chains.associate { it.id to it.hops.size })
        entries.entries.removeIf { now - it.value.at > MAX_AGE_SECONDS }
        while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
    }

    fun hashes(): List<Bytes> = entries.keys.toList()

    /** The bonds the packet reported, or null if it isn't one of ours (or was settled). */
    fun remove(hash: Bytes): Map<Bytes, Int>? = entries.remove(hash)?.chains

    fun clear() = entries.clear()

    fun encode(): ByteArray {
        val w = ByteWriter().u8(VERSION).u16(entries.size)
        for ((hash, e) in entries) {
            w.raw(hash).i64(e.at).u16(e.chains.size)
            e.chains.forEach { (id, hops) -> w.raw(id).u16(hops) }
        }
        return w.toByteArray()
    }

    companion object {
        private const val VERSION = 1
        private const val MAX_ENTRIES = 32
        private const val MAX_AGE_SECONDS = 30L * 86_400

        fun decode(bytes: ByteArray?): RelayedPackets {
            val map = LinkedHashMap<Bytes, Entry>()
            if (bytes == null) return RelayedPackets(map)
            // Only bookkeeping: if it can't be read, start empty and let online sync settle it.
            runCatching {
                val r = ByteReader(bytes)
                if (r.u8() != VERSION) return RelayedPackets(map)
                repeat(r.u16()) {
                    val hash = r.bytes(SyncReceipt.HASH_SIZE)
                    val at = r.i64()
                    val chains = LinkedHashMap<Bytes, Int>()
                    repeat(r.u16()) { chains[r.bytes(Bond.ID_SIZE)] = r.u16() }
                    map[hash] = Entry(at, chains)
                }
            }.onFailure { map.clear() }
            return RelayedPackets(map)
        }
    }
}
