package com.pqopay.server

import com.pqopay.core.BondChain
import com.pqopay.core.Bytes

class BondRecord(val chain: BondChain, val retired: Boolean)

/** Storage for [Ledger]. Each [tx] block commits as a whole or not at all. */
interface LedgerStore {
    fun <T> tx(block: LedgerTx.() -> T): T
}

interface LedgerTx {
    fun account(id: Bytes): Account?
    fun insertAccount(account: Account): Account
    fun freeze(id: Bytes)

    /** Returns false if [paymentRef] was already used. */
    fun insertLoad(account: Bytes, amount: Long, currency: String, paymentRef: String): Boolean

    fun insertBond(chain: BondChain, mintedFor: Bytes)

    /** Loads a bond and holds it until the transaction ends. */
    fun lockBond(id: Bytes): BondRecord?
    fun updateChain(chain: BondChain)
    fun lockLiveBondsOwnedBy(owner: Bytes): List<BondChain>
    fun retire(ids: List<Bytes>, at: Long)

    /** Records the first sighting of a fork; repeats of the same fork are ignored. */
    fun recordDoubleSpend(spend: DoubleSpend, conflicting: BondChain)
    fun doubleSpends(): List<DoubleSpend>
}

/**
 * Keeps everything in memory behind one lock. Handy for tests and quick local runs;
 * nothing survives a restart.
 */
class InMemoryStore : LedgerStore {
    private class Row(var chain: BondChain, var retired: Boolean = false)

    private val accounts = HashMap<Bytes, Account>()
    private val bonds = LinkedHashMap<Bytes, Row>()
    private val spends = ArrayList<DoubleSpend>()
    private val paymentRefs = HashSet<String>()

    override fun <T> tx(block: LedgerTx.() -> T): T = synchronized(this) {
        // Snapshot so a failed block leaves nothing half-applied, like a rollback.
        val a = HashMap(accounts)
        val b = bonds.mapValuesTo(LinkedHashMap()) { Row(it.value.chain, it.value.retired) }
        val s = ArrayList(spends)
        val p = HashSet(paymentRefs)
        try {
            Tx().block()
        } catch (e: Throwable) {
            accounts.clear(); accounts.putAll(a)
            bonds.clear(); bonds.putAll(b)
            spends.clear(); spends.addAll(s)
            paymentRefs.clear(); paymentRefs.addAll(p)
            throw e
        }
    }

    private inner class Tx : LedgerTx {
        override fun account(id: Bytes) = accounts[id]

        override fun insertAccount(account: Account) = account.also { accounts[it.id] = it }

        override fun freeze(id: Bytes) {
            accounts[id]?.let { accounts[id] = Account(it.id, it.publicKey, it.kemPublicKey, frozen = true) }
        }

        override fun insertLoad(account: Bytes, amount: Long, currency: String, paymentRef: String) = paymentRefs.add(paymentRef)

        override fun insertBond(chain: BondChain, mintedFor: Bytes) {
            bonds[chain.id] = Row(chain)
        }

        override fun lockBond(id: Bytes) = bonds[id]?.let { BondRecord(it.chain, it.retired) }

        override fun updateChain(chain: BondChain) {
            bonds.getValue(chain.id).chain = chain
        }

        override fun lockLiveBondsOwnedBy(owner: Bytes) = bonds.values.filter { !it.retired && it.chain.owner == owner }.map { it.chain }

        override fun retire(ids: List<Bytes>, at: Long) = ids.forEach { bonds.getValue(it).retired = true }

        override fun recordDoubleSpend(spend: DoubleSpend, conflicting: BondChain) {
            if (spends.none { it.bondId == spend.bondId && it.hopIndex == spend.hopIndex }) spends += spend
        }

        override fun doubleSpends() = spends.toList()
    }
}
