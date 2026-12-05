package com.pqopay.core

import com.pqopay.core.crypto.MlDsa
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class SyncReceiptTest {
    private val issuer = MlDsa.generate()
    private val packet = Random(3).nextBytes(4_000)
    private val bond = Bytes(Random(4).nextBytes(Bond.ID_SIZE))
    private val receipt = SyncReceipt.sign(issuer, packet, issuer.id, 1_800_000_000L, 2, 1, 0, listOf(bond))

    @Test
    fun `round trips and verifies with the issuer key`() {
        val back = SyncReceipt.decode(receipt.encode())
        assertTrue(back.verify(issuer.publicKey))
        assertEquals(SyncReceipt.packetHash(packet), back.packetHash)
        assertEquals(2, back.accepted)
        assertEquals(1, back.alreadyKnown)
        assertEquals(listOf(bond), back.doubleSpends)
    }

    @Test
    fun `an edited receipt or another key fails`() {
        val bytes = receipt.encode()
        val offset = SyncReceipt.HASH_OFFSET + 64 + 8 + 1   // low byte of `accepted`
        bytes[offset] = (bytes[offset] + 1).toByte()
        assertFalse(SyncReceipt.decode(bytes).verify(issuer.publicKey))
        assertFalse(receipt.verify(MlDsa.generate().publicKey))
    }

    @Test
    fun `relays find the packet hash at a fixed offset`() {
        val bytes = receipt.encode()
        val hash = bytes.copyOfRange(SyncReceipt.HASH_OFFSET, SyncReceipt.HASH_OFFSET + SyncReceipt.HASH_SIZE)
        assertArrayEquals(SyncReceipt.packetHash(packet).toByteArray(), hash)
    }
}
