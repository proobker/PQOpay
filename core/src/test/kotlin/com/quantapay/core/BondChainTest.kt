package com.quantapay.core

import com.quantapay.core.crypto.MlDsa
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class BondChainTest {
    private val issuer = MlDsa.generate()
    private val alice = MlDsa.generate()
    private val bob = MlDsa.generate()
    private val carol = MlDsa.generate()
    private val now = 1_800_000_000L

    private fun mint(amount: Long = 1_000) =
        BondChain(Bond.mint(issuer, alice.id, amount, "USD", now))

    @Test
    fun `fresh bond verifies and round trips`() {
        val chain = mint()
        chain.verify(issuer.publicKey, now)
        val decoded = BondChain.decode(chain.encode())
        decoded.verify(issuer.publicKey, now)
        assertEquals(alice.id, decoded.owner)
    }

    @Test
    fun `handover moves ownership`() {
        val chain = mint().transferTo(alice, bob.id, now + 10).transferTo(bob, carol.id, now + 20)
        val decoded = BondChain.decode(chain.encode())
        decoded.verify(issuer.publicKey, now + 30)
        assertEquals(carol.id, decoded.owner)
        assertEquals(2, decoded.hops.size)
    }

    @Test
    fun `only the owner can hand over`() {
        assertThrows<InvalidBondException> { mint().transferTo(bob, carol.id, now) }
    }

    @Test
    fun `forged issuer is rejected`() {
        val fake = MlDsa.generate()
        val chain = BondChain(Bond.mint(fake, alice.id, 1_000, "USD", now))
        assertThrows<InvalidBondException> { chain.verify(issuer.publicKey, now) }
    }

    @Test
    fun `tampered amount is rejected`() {
        val b = mint().bond
        val bumped = Bond(b.id, 9_999_999, b.currency, b.issuedAt, b.expiresAt, b.owner, b.issuerSignature)
        assertThrows<InvalidBondException> { BondChain(bumped).verify(issuer.publicKey, now) }
    }

    @Test
    fun `swapping the recipient of a hop breaks it`() {
        val chain = mint().transferTo(alice, bob.id, now)
        val h = chain.hops[0]
        val redirected = BondChain(chain.bond, listOf(Hop(h.index, h.fromKey, carol.id, h.at, h.signature)))
        assertThrows<InvalidBondException> { redirected.verify(issuer.publicKey, now) }
    }

    @Test
    fun `expired bonds cannot move`() {
        val chain = mint()
        val later = now + Bond.LIFETIME_SECONDS
        assertThrows<InvalidBondException> { chain.verify(issuer.publicKey, later) }
        assertThrows<InvalidBondException> { chain.transferTo(alice, bob.id, later) }
        chain.verifyStructure(issuer.publicKey)
    }

    @Test
    fun `hop limit is enforced`() {
        val people = listOf(alice, bob, carol, alice, bob)
        var chain = mint()
        for (i in 0 until BondChain.MAX_HOPS) chain = chain.transferTo(people[i], people[i + 1].id, now + i)
        assertThrows<InvalidBondException> { chain.transferTo(people[4], carol.id, now + 9) }
    }

    @Test
    fun `fork point finds a double spend`() {
        val base = mint()
        val toBob = base.transferTo(alice, bob.id, now + 1)
        val toCarol = base.transferTo(alice, carol.id, now + 2)
        assertEquals(0, toBob.forkPoint(toCarol))

        val onward = toBob.transferTo(bob, carol.id, now + 3)
        assertNull(toBob.forkPoint(onward))
        assertTrue(toBob.isPrefixOf(onward))
    }
}
