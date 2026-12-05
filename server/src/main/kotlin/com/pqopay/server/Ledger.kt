package com.pqopay.server

import com.pqopay.core.Bond
import com.pqopay.core.BondChain
import com.pqopay.core.Bytes
import com.pqopay.core.Denominations
import com.pqopay.core.InvalidBondException
import com.pqopay.core.SyncReceipt
import com.pqopay.core.TransportKey
import com.pqopay.core.crypto.Sha3
import com.pqopay.core.crypto.SigningKey

class Account(val id: Bytes, val publicKey: ByteArray, val kemPublicKey: ByteArray, val frozen: Boolean = false)

data class DoubleSpend(val cheater: Bytes, val bondId: Bytes, val hopIndex: Int, val detectedAt: Long)

sealed interface IngestResult {
    data object Accepted : IngestResult
    data object AlreadyKnown : IngestResult
    data class Rejected(val reason: String) : IngestResult
    data class Conflict(val spend: DoubleSpend) : IngestResult
}

class DuplicatePaymentException : PaymentFailedException("payment already used")

// Double spends: the first chain to arrive wins; the account that signed both is frozen.
class Ledger(
    private val issuer: SigningKey,
    val currency: String,
    private val store: LedgerStore = InMemoryStore(),
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    val issuerPublicKey: ByteArray get() = issuer.publicKey

    fun signTransportKey(transportPublicKey: ByteArray) = TransportKey.sign(issuer, transportPublicKey)

    fun signReceipt(packet: ByteArray, account: Bytes, accepted: Int, known: Int, rejected: Int, doubleSpends: List<Bytes>) =
        SyncReceipt.sign(issuer, packet, account, clock(), accepted, known, rejected, doubleSpends)

    fun register(publicKey: ByteArray, kemPublicKey: ByteArray): Account = store.tx {
        val id = Sha3.hash(publicKey)
        val existing = account(id) ?: insertAccount(Account(id, publicKey.copyOf(), kemPublicKey.copyOf()))
        check(existing.kemPublicKey.contentEquals(kemPublicKey)) { "account already registered with another encryption key" }
        existing
    }

    fun account(id: Bytes): Account? = store.tx { account(id) }

    fun doubleSpends(): List<DoubleSpend> = store.tx { doubleSpends() }

    fun load(accountId: Bytes, amount: Long, paymentRef: String): List<BondChain> = store.tx {
        val account = account(accountId) ?: error("unknown account")
        check(!account.frozen) { "account is frozen" }
        if (!insertLoad(accountId, amount, currency, paymentRef)) throw DuplicatePaymentException()
        mint(accountId, amount)
    }

    fun ingest(chain: BondChain): IngestResult {
        try {
            chain.verifyStructure(issuer.publicKey)
        } catch (e: InvalidBondException) {
            return IngestResult.Rejected(e.message ?: "invalid bond")
        }
        return store.tx {
            val record = lockBond(chain.id) ?: return@tx IngestResult.Rejected("unknown bond")
            val known = record.chain

            known.forkPoint(chain)?.let { return@tx conflict(known, it) }

            if (chain.hops.size <= known.hops.size) return@tx IngestResult.AlreadyKnown

            if (record.retired) return@tx conflict(chain, known.hops.size)

            updateChain(chain)
            IngestResult.Accepted
        }
    }

    class Refreshed(val retired: List<Bytes>, val fresh: List<BondChain>)

    fun refresh(accountId: Bytes): Refreshed = store.tx {
        val account = account(accountId) ?: error("unknown account")
        check(!account.frozen) { "account is frozen" }
        val held = lockLiveBondsOwnedBy(accountId)
        val total = held.sumOf { it.amount }
        if (total == 0L) return@tx Refreshed(emptyList(), emptyList())
        retire(held.map { it.id }, clock())
        Refreshed(held.map { it.id }, mint(accountId, total))
    }

    fun heldBy(owner: Bytes): List<BondChain> = store.tx { lockLiveBondsOwnedBy(owner) }

    private fun LedgerTx.mint(owner: Bytes, amount: Long): List<BondChain> {
        val now = clock()
        return Denominations.split(amount).map { value ->
            BondChain(Bond.mint(issuer, owner, value, currency, now)).also { insertBond(it, owner) }
        }
    }

    private fun LedgerTx.conflict(chain: BondChain, hopIndex: Int): IngestResult.Conflict {
        val cheater = if (hopIndex < chain.hops.size) chain.hops[hopIndex].from else chain.bond.owner
        val spend = DoubleSpend(cheater, chain.id, hopIndex, clock())
        recordDoubleSpend(spend, chain)
        freeze(cheater)
        return IngestResult.Conflict(spend)
    }
}
