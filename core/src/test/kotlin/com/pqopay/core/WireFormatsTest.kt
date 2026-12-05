package com.pqopay.core

import com.pqopay.core.crypto.MlDsa
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.random.Random

class WireFormatsTest {
    private val issuer = MlDsa.generate()
    private val alice = MlDsa.generate()
    private val bob = MlDsa.generate()
    private val now = 1_800_000_000L

    @Test
    fun `payment request round trips through text`() {
        val req = PaymentRequest(bob.id, 1_250, "EUR")
        val back = PaymentRequest.fromQrText(req.toQrText())
        assertEquals(bob.id, back.recipient)
        assertEquals(1_250, back.amount)
        assertEquals("EUR", back.currency)
    }

    @Test
    fun `frames reassemble in any order with repeats`() {
        val payload = Random(7).nextBytes(10_000)
        val frames = QrFrames.encode(payload, transferId = 42)
        val asm = Chunks.Assembler()
        (frames.shuffled(Random(1)) + frames.take(3)).forEach { asm.add(QrFrames.decode(it)) }
        assertTrue(asm.isComplete)
        assertArrayEquals(payload, asm.payload())
    }

    @Test
    fun `a new transfer resets the assembler`() {
        val asm = Chunks.Assembler()
        asm.add(Chunks.split(ByteArray(100), 40, 1)[0])
        val second = Chunks.split(ByteArray(30) { 1 }, 40, 2)
        second.forEach { asm.add(it) }
        assertTrue(asm.isComplete)
        assertEquals(30, asm.payload().size)
    }

    @Test
    fun `payment verifies only for its recipient`() {
        val chains = Denominations.split(1_700).map {
            BondChain(Bond.mint(issuer, alice.id, it, "USD", now)).transferTo(alice, bob.id, now)
        }
        val payment = Payment.decode(Payment(chains).encode())
        assertEquals(1_700, payment.amount)
        payment.verifyFor(bob.id, issuer.publicKey, now)
        assertThrows<InvalidBondException> { payment.verifyFor(alice.id, issuer.publicKey, now) }
    }

    @Test
    fun `sync batch signature covers its contents`() {
        val chain = BondChain(Bond.mint(issuer, alice.id, 500, "USD", now))
        val batch = SyncBatch.decode(SyncBatch.create(alice, listOf(chain), now).encode())
        assertTrue(batch.verifySignature())
        assertEquals(alice.id, batch.account)

        val other = BondChain(Bond.mint(issuer, alice.id, 500, "USD", now))
        val swapped = SyncBatch(batch.accountKey, batch.createdAt, listOf(other), batch.signature)
        assertFalse(swapped.verifySignature())
    }

    @Test
    fun `request auth rejects a changed body`() {
        val h = RequestAuth.headers(alice, "POST", "/v1/load", "a".toByteArray(), now)
        val sig = h.getValue(RequestAuth.HEADER_SIGNATURE)
        assertTrue(RequestAuth.verify(alice.publicKey, "POST", "/v1/load", now, "a".toByteArray(), sig))
        assertFalse(RequestAuth.verify(alice.publicKey, "POST", "/v1/load", now, "b".toByteArray(), sig))
    }

    @Test
    fun `denominations split and pick exact change`() {
        assertEquals(listOf(5_000L, 2_000L, 200L, 50L, 25L), Denominations.split(7_275))
        assertEquals(listOf(100_000L, 100_000L, 50_000L, 10_000L, 5_000L), Denominations.split(265_000))
        val wallet = listOf(5_000L, 2_000L, 2_000L, 500L, 200L, 100L).map {
            BondChain(Bond.mint(issuer, alice.id, it, "USD", now))
        }
        assertEquals(4_700, Denominations.pickExact(wallet, 4_700)!!.sumOf { it.amount })
        assertNull(Denominations.pickExact(wallet, 4_750))
        assertNull(Denominations.pickExact(wallet, 1_000_000))
    }
}
