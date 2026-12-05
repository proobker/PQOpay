package com.pqopay.server

import com.pqopay.core.crypto.KemKey
import com.pqopay.core.crypto.MlDsa
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class LedgerTest {
    private var now = 1_800_000_000L
    private val ledger = Ledger(MlDsa.generate(), "USD") { now }
    private val alice = MlDsa.generate()
    private val bob = MlDsa.generate()
    private val carol = MlDsa.generate()
    private val aliceAcct = ledger.register(alice.publicKey, KemKey.generate().publicKey)
    private val bobAcct = ledger.register(bob.publicKey, KemKey.generate().publicKey)

    @Test
    fun `minted bonds add up to the loaded amount`() {
        val bonds = ledger.mint(aliceAcct, 12_345)
        assertEquals(12_345, bonds.sumOf { it.amount })
        bonds.forEach { it.verify(ledger.issuerPublicKey, now) }
    }

    @Test
    fun `a handover is accepted once`() {
        val bond = ledger.mint(aliceAcct, 1_000).single()
        val paid = bond.transferTo(alice, bob.id, now)
        assertEquals(IngestResult.Accepted, ledger.ingest(paid))
        assertEquals(IngestResult.AlreadyKnown, ledger.ingest(paid))
        assertEquals(IngestResult.AlreadyKnown, ledger.ingest(bond))
    }

    @Test
    fun `paying two people with one bond freezes the payer`() {
        val bond = ledger.mint(aliceAcct, 1_000).single()
        ledger.ingest(bond.transferTo(alice, bob.id, now))
        val second = ledger.ingest(bond.transferTo(alice, carol.id, now + 5))

        assertTrue(second is IngestResult.Conflict)
        assertEquals(alice.id, (second as IngestResult.Conflict).spend.cheater)
        assertTrue(aliceAcct.frozen)
        assertThrows<IllegalStateException> { ledger.mint(aliceAcct, 100) }
    }

    @Test
    fun `refreshing a bond you already handed over is a double spend`() {
        val bond = ledger.mint(aliceAcct, 1_000).single()
        val handedOver = bond.transferTo(alice, bob.id, now)
        ledger.refresh(aliceAcct)

        assertTrue(ledger.ingest(handedOver) is IngestResult.Conflict)
        assertTrue(aliceAcct.frozen)
    }

    @Test
    fun `refresh swaps received bonds for fresh ones`() {
        val paid = ledger.mint(aliceAcct, 700).map { it.transferTo(alice, bob.id, now) }
        paid.forEach { ledger.ingest(it) }

        now += 40 * 24 * 3600
        val fresh = ledger.refresh(bobAcct)
        assertEquals(700, fresh.sumOf { it.amount })
        fresh.forEach { it.verify(ledger.issuerPublicKey, now) }
        assertTrue(ledger.heldBy(alice.id).isEmpty())
    }

    @Test
    fun `bonds from another issuer are rejected`() {
        val rogue = Ledger(MlDsa.generate(), "USD") { now }
        val bond = rogue.mint(rogue.register(alice.publicKey, KemKey.generate().publicKey), 500).single()
        assertTrue(ledger.ingest(bond) is IngestResult.Rejected)
    }
}
