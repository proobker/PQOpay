package com.pqopay.server

import com.pqopay.core.Bond
import com.pqopay.core.BondChain
import com.pqopay.core.Bytes
import com.pqopay.core.Denominations
import com.pqopay.core.InvalidBondException
import com.pqopay.core.TransportKey
import com.pqopay.core.crypto.Sha3
import com.pqopay.core.crypto.SigningKey

class Account(val id: Bytes, val publicKey: ByteArray, val kemPublicKey: ByteArray) {
    var frozen = false
}

/** Someone signed the same bond over to two different people. */
data class DoubleSpend(val cheater: Bytes, val bondId: Bytes, val hopIndex: Int, val detectedAt: Long)

sealed interface IngestResult {
    data object Accepted : IngestResult
    data object AlreadyKnown : IngestResult
    data class Rejected(val reason: String) : IngestResult
    data class Conflict(val spend: DoubleSpend) : IngestResult
}

/**
 * The issuer's view of every bond. Kept in memory for now; everything goes through the
 * synchronized methods below so swapping in a database later is a contained change.
 *
 * Policy on double spends: whichever chain reaches us first is the real one. The other
 * recipient is owed the value, and the account that signed both handovers is frozen so
 * it can be recovered from the cheater (accounts are tied to real money, so there is
 * someone to recover it from).
 */
class Ledger(
    private val issuer: SigningKey,
    val currency: String,
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private class BondRecord(var chain: BondChain, var retired: Boolean = false)

    private val accounts = HashMap<Bytes, Account>()
    private val bonds = HashMap<Bytes, BondRecord>()
    private val doubleSpends = ArrayList<DoubleSpend>()

    val issuerPublicKey: ByteArray get() = issuer.publicKey

    fun signTransportKey(transportPublicKey: ByteArray) = TransportKey.sign(issuer, transportPublicKey)

    @Synchronized
    fun register(publicKey: ByteArray, kemPublicKey: ByteArray): Account {
        val id = Sha3.hash(publicKey)
        accounts[id]?.let {
            check(it.kemPublicKey.contentEquals(kemPublicKey)) { "account already registered with another encryption key" }
            return it
        }
        return Account(id, publicKey.copyOf(), kemPublicKey.copyOf()).also { accounts[id] = it }
    }

    @Synchronized
    fun account(id: Bytes): Account? = accounts[id]

    @Synchronized
    fun doubleSpends(): List<DoubleSpend> = doubleSpends.toList()

    /** Mints bonds for money that has already been collected. */
    @Synchronized
    fun mint(account: Account, amount: Long): List<BondChain> {
        check(!account.frozen) { "account is frozen" }
        val now = clock()
        return Denominations.split(amount).map { value ->
            BondChain(Bond.mint(issuer, account.id, value, currency, now)).also {
                bonds[it.id] = BondRecord(it)
            }
        }
    }

    @Synchronized
    fun ingest(chain: BondChain): IngestResult {
        try {
            chain.verifyStructure(issuer.publicKey)
        } catch (e: InvalidBondException) {
            return IngestResult.Rejected(e.message ?: "invalid bond")
        }
        val record = bonds[chain.id] ?: return IngestResult.Rejected("unknown bond")
        val known = record.chain

        known.forkPoint(chain)?.let { return conflict(known, it) }

        if (chain.hops.size <= known.hops.size) return IngestResult.AlreadyKnown

        // The chain extends what we have. If the bond was already cashed in by its owner
        // at that point, then the owner also spent it offline.
        if (record.retired) return conflict(chain, known.hops.size)

        record.chain = chain
        return IngestResult.Accepted
    }

    /**
     * Cashes in every live bond the account holds (including expired ones and ones at the
     * hop limit) and mints fresh bonds for the same total.
     */
    @Synchronized
    fun refresh(account: Account): List<BondChain> {
        check(!account.frozen) { "account is frozen" }
        val held = bonds.values.filter { !it.retired && it.chain.owner == account.id }
        val total = held.sumOf { it.chain.amount }
        if (total == 0L) return emptyList()
        held.forEach { it.retired = true }
        return mint(account, total)
    }

    @Synchronized
    fun heldBy(account: Bytes): List<BondChain> =
        bonds.values.filter { !it.retired && it.chain.owner == account }.map { it.chain }

    private fun conflict(chain: BondChain, hopIndex: Int): IngestResult.Conflict {
        val cheater = if (hopIndex < chain.hops.size) chain.hops[hopIndex].from else chain.bond.owner
        val spend = DoubleSpend(cheater, chain.id, hopIndex, clock())
        if (doubleSpends.none { it.bondId == spend.bondId && it.hopIndex == spend.hopIndex }) {
            doubleSpends += spend
        }
        accounts[cheater]?.frozen = true
        return IngestResult.Conflict(spend)
    }
}
