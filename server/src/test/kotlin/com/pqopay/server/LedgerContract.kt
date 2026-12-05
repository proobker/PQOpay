package com.pqopay.server

import com.pqopay.core.Bytes
import com.pqopay.core.crypto.KemKey
import com.pqopay.core.crypto.MlDsa
import com.pqopay.core.crypto.SigningKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Ledger rules, run against every [LedgerStore] implementation. */
abstract class LedgerContract {
    abstract fun store(): LedgerStore

    /** Called before each test, ahead of any setup that writes to the store. */
    open fun clearStore() {}

    private var now = 1_800_000_000L
    private val issuer = MlDsa.generate()
    private lateinit var ledger: Ledger
    private val alice = MlDsa.generate()
    private val bob = MlDsa.generate()
    private val carol = MlDsa.generate()
    private var refs = 0

    private fun newLedger(store: LedgerStore = store()) = Ledger(issuer, "NPR", store) { now }

    private fun Ledger.join(key: SigningKey) = register(key.publicKey, KemKey.generate().publicKey)

    private fun Ledger.load(key: SigningKey, amount: Long) = load(key.id, amount, "ref-${refs++}")

    private fun frozen(id: Bytes) = ledger.account(id)!!.frozen

    @BeforeEach
    fun setUp() {
        clearStore()
        ledger = newLedger()
        ledger.join(alice)
        ledger.join(bob)
    }

    @Test
    fun `minted bonds add up to the loaded amount`() {
        val bonds = ledger.load(alice, 12_345)
        assertEquals(12_345, bonds.sumOf { it.amount })
        bonds.forEach { it.verify(ledger.issuerPublicKey, now) }
        assertEquals(12_345, ledger.heldBy(alice.id).sumOf { it.amount })
    }

    @Test
    fun `a payment reference can only be used once`() {
        ledger.load(alice.id, 1_000, "card-123")
        assertThrows<DuplicatePaymentException> { ledger.load(alice.id, 1_000, "card-123") }
        assertEquals(1_000, ledger.heldBy(alice.id).sumOf { it.amount })
    }

    @Test
    fun `registering twice returns the same account`() {
        val kem = KemKey.generate().publicKey
        val a = ledger.register(carol.publicKey, kem)
        val b = ledger.register(carol.publicKey, kem)
        assertEquals(a.id, b.id)
        assertThrows<IllegalStateException> { ledger.register(carol.publicKey, KemKey.generate().publicKey) }
    }

    @Test
    fun `a handover is accepted once`() {
        val bond = ledger.load(alice, 1_000).single()
        val paid = bond.transferTo(alice, bob.id, now)
        assertEquals(IngestResult.Accepted, ledger.ingest(paid))
        assertEquals(IngestResult.AlreadyKnown, ledger.ingest(paid))
        assertEquals(IngestResult.AlreadyKnown, ledger.ingest(bond))
        assertEquals(1_000, ledger.heldBy(bob.id).sumOf { it.amount })
    }

    @Test
    fun `paying two people with one bond freezes the payer`() {
        val bond = ledger.load(alice, 1_000).single()
        ledger.ingest(bond.transferTo(alice, bob.id, now))
        val second = ledger.ingest(bond.transferTo(alice, carol.id, now + 5))

        assertTrue(second is IngestResult.Conflict)
        assertEquals(alice.id, (second as IngestResult.Conflict).spend.cheater)
        assertTrue(frozen(alice.id))
        assertThrows<IllegalStateException> { ledger.load(alice, 100) }
        assertEquals(1, ledger.doubleSpends().size)

        ledger.ingest(bond.transferTo(alice, carol.id, now + 6))
        assertEquals(1, ledger.doubleSpends().size)
    }

    @Test
    fun `refreshing a bond you already handed over is a double spend`() {
        val bond = ledger.load(alice, 1_000).single()
        val handedOver = bond.transferTo(alice, bob.id, now)
        ledger.refresh(alice.id)

        assertTrue(ledger.ingest(handedOver) is IngestResult.Conflict)
        assertTrue(frozen(alice.id))
    }

    @Test
    fun `refresh swaps received bonds for fresh ones`() {
        val paid = ledger.load(alice, 700).map { it.transferTo(alice, bob.id, now) }
        paid.forEach { ledger.ingest(it) }

        now += 40 * 24 * 3600
        val refreshed = ledger.refresh(bob.id)
        val fresh = refreshed.fresh
        assertEquals(paid.map { it.id }.toSet(), refreshed.retired.toSet())
        assertEquals(700, fresh.sumOf { it.amount })
        fresh.forEach { it.verify(ledger.issuerPublicKey, now) }
        assertTrue(ledger.heldBy(alice.id).isEmpty())
        assertEquals(700, ledger.heldBy(bob.id).sumOf { it.amount })
        assertEquals(fresh.map { it.id }.toSet(), ledger.refresh(bob.id).retired.toSet())
    }

    @Test
    fun `bonds from another issuer are rejected`() {
        val rogue = Ledger(MlDsa.generate(), "NPR", InMemoryStore()) { now }
        rogue.join(alice)
        val bond = rogue.load(alice.id, 500, "x").single()
        assertTrue(ledger.ingest(bond) is IngestResult.Rejected)
    }

    @Test
    fun `two syncs racing with the same double spend agree on one winner`() {
        val bond = ledger.load(alice, 1_000).single()
        val toBob = bond.transferTo(alice, bob.id, now)
        val toCarol = bond.transferTo(alice, carol.id, now)

        val pool = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        val results = listOf(toBob, toCarol).map { chain ->
            pool.submit<IngestResult> {
                start.await()
                ledger.ingest(chain)
            }
        }
        start.countDown()
        val outcomes = results.map { it.get(30, TimeUnit.SECONDS) }
        pool.shutdown()

        assertEquals(1, outcomes.count { it == IngestResult.Accepted })
        assertEquals(1, outcomes.count { it is IngestResult.Conflict })
        assertEquals(1_000, ledger.heldBy(bob.id).sumOf { it.amount } + ledger.heldBy(carol.id).sumOf { it.amount })
    }

    @Test
    fun `failed transactions leave nothing behind`() {
        val frozenAcct = carol
        ledger.join(frozenAcct)
        val bond = ledger.load(frozenAcct, 500).single()
        ledger.ingest(bond.transferTo(frozenAcct, bob.id, now))
        ledger.ingest(bond.transferTo(frozenAcct, alice.id, now))
        assertTrue(frozen(frozenAcct.id))

        assertThrows<IllegalStateException> { ledger.load(frozenAcct.id, 900, "after-freeze") }
        // The reference wasn't consumed by the failed attempt.
        ledger.load(alice.id, 900, "after-freeze")
    }
}

class InMemoryLedgerTest : LedgerContract() {
    override fun store() = InMemoryStore()
}
