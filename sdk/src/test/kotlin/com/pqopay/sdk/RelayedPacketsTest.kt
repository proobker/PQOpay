package com.pqopay.sdk

import com.pqopay.core.Bond
import com.pqopay.core.BondChain
import com.pqopay.core.SyncReceipt
import com.pqopay.core.crypto.MlDsa
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class RelayedPacketsTest {
    private val issuer = MlDsa.generate()
    private val alice = MlDsa.generate()
    private val bob = MlDsa.generate()
    private val now = 1_800_000_000L
    private val paid = BondChain(Bond.mint(issuer, alice.id, 500, "NPR", now)).transferTo(alice, bob.id, now)
    private val packet = Random(9).nextBytes(3_000)
    private val hash = SyncReceipt.packetHash(packet)

    @Test
    fun `survives saving and gives back what the packet reported`() {
        val r = RelayedPackets.decode(null)
        r.add(hash, listOf(paid), now)
        val back = RelayedPackets.decode(r.encode())
        assertEquals(listOf(hash), back.hashes())
        assertEquals(mapOf(paid.id to 1), back.remove(hash))
        assertNull(back.remove(hash))   // a receipt only settles a packet once
    }

    @Test
    fun `unreadable bookkeeping starts empty`() {
        assertTrue(RelayedPackets.decode(byteArrayOf(1, 0, 5, 9)).hashes().isEmpty())
    }

    @Test
    fun `old and excess entries are dropped`() {
        val r = RelayedPackets.decode(null)
        r.add(SyncReceipt.packetHash(byteArrayOf(0)), listOf(paid), now - 40L * 86_400)
        repeat(40) { r.add(SyncReceipt.packetHash(byteArrayOf(it.toByte(), 1)), listOf(paid), now) }
        assertEquals(32, r.hashes().size)
    }
}
