package com.pqopay.core

import com.pqopay.core.crypto.MlDsa
import com.pqopay.core.crypto.Sha3
import com.pqopay.core.crypto.SigningKey
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals

class OfflineIssuerTest {
    @Test
    fun moneyMintedOnOnePhoneIsAcceptedByAnother() {
        val seed = Sha3.hash("PQOpay offline demo issuer".toByteArray()).toByteArray()
        // Each phone builds the issuer from the same seed; they must agree on its public key.
        val issuerA = SigningKey(seed)
        val issuerB = SigningKey(seed)
        val alice = MlDsa.generate()
        val bob = MlDsa.generate()
        val now = System.currentTimeMillis() / 1000

        val held = Denominations.split(1_250).map { BondChain(Bond.mint(issuerA, alice.id, it, "NPR", now)) }
        val sent = Denominations.pickExact(held, 1_250)!!.map { it.transferTo(alice, bob.id, now) }
        val received = Payment.decode(Payment(sent).encode())

        received.verifyFor(bob.id, issuerB.publicKey, now)
        assertEquals(1_250L, received.amount)
    }
}
