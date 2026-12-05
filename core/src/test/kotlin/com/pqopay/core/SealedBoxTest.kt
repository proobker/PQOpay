package com.pqopay.core

import com.pqopay.core.crypto.DecryptionException
import com.pqopay.core.crypto.KemKey
import com.pqopay.core.crypto.MlDsa
import com.pqopay.core.crypto.SealedBox
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.random.Random

class SealedBoxTest {
    private val key = KemKey.generate()

    @Test
    fun `seal and open`() {
        val msg = Random(3).nextBytes(5_000)
        val box = SealedBox.seal(key.publicKey, msg, "test")
        assertEquals(msg.size + SealedBox.OVERHEAD, box.size)
        assertArrayEquals(msg, key.open(box, "test"))
    }

    @Test
    fun `key survives a round trip through its seed`() {
        val restored = KemKey(key.seedBytes())
        assertArrayEquals(key.publicKey, restored.publicKey)
        assertArrayEquals("hi".toByteArray(), restored.open(SealedBox.seal(key.publicKey, "hi".toByteArray(), "c"), "c"))
    }

    @Test
    fun `wrong key, wrong context or tampering all fail`() {
        val box = SealedBox.seal(key.publicKey, "secret".toByteArray(), "a")
        assertThrows<DecryptionException> { KemKey.generate().open(box, "a") }
        assertThrows<DecryptionException> { key.open(box, "b") }
        for (pos in listOf(5, 40, 1100, box.size - 1)) {
            val bad = box.copyOf().also { it[pos] = (it[pos].toInt() xor 1).toByte() }
            assertThrows<DecryptionException> { key.open(bad, "a") }
        }
        assertThrows<DecryptionException> { key.open(box.copyOf(100), "a") }
    }

    @Test
    fun `same message seals differently each time`() {
        val m = "x".toByteArray()
        assertFalse(SealedBox.seal(key.publicKey, m, "c").contentEquals(SealedBox.seal(key.publicKey, m, "c")))
    }

    @Test
    fun `transport key must be vouched for by the issuer`() {
        val issuer = MlDsa.generate()
        val sig = TransportKey.sign(issuer, key.publicKey)
        assertTrue(TransportKey.verify(issuer.publicKey, key.publicKey, sig))
        assertFalse(TransportKey.verify(issuer.publicKey, KemKey.generate().publicKey, sig))
        assertFalse(TransportKey.verify(MlDsa.generate().publicKey, key.publicKey, sig))
    }
}
