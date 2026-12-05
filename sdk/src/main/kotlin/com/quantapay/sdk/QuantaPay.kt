package com.quantapay.sdk

import android.content.Context
import com.quantapay.core.BondChain
import com.quantapay.core.Bytes
import com.quantapay.core.Chunks
import com.quantapay.core.Denominations
import com.quantapay.core.InvalidBondException
import com.quantapay.core.Payment
import com.quantapay.core.PaymentRequest
import com.quantapay.core.QrFrames
import com.quantapay.core.SyncBatch
import com.quantapay.core.crypto.MlDsa
import com.quantapay.core.crypto.SigningKey
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.SecureRandom

class QuantaPayConfig(
    val serverUrl: String,
    /**
     * Pin the issuer key in release builds. If left null it is fetched from the server on
     * first setup, which trusts whatever server the device first talks to.
     */
    val issuerPublicKey: ByteArray? = null,
    val qrFrameBytes: Int = QrFrames.DEFAULT_FRAME_BYTES,
)

class PaymentException(message: String) : Exception(message)

/** Frames to show as an animated QR, in a loop, until the receiver has them all. */
class OutgoingPayment(val amount: Long, val frames: List<String>)

class SyncSummary(val accepted: Int, val rejected: List<String>, val doubleSpends: List<String>)

/**
 * Entry point to the SDK. One instance per process; every method is safe to call from
 * any coroutine.
 *
 * Offline flow:
 *  1. receiver calls [requestPayment] and shows the QR text,
 *  2. payer scans it and calls [pay], then shows the returned frames,
 *  3. receiver scans frames into a [Chunks.Assembler] and hands the payload to [receive].
 *
 * Anything that moved offline is queued and reported by [sync] when online, or handed to a
 * relay via [relayPacket] when not.
 */
class QuantaPay private constructor(
    private val config: QuantaPayConfig,
    private val store: SecureStore,
    private var state: WalletState,
) {
    private val lock = Mutex()
    private val api = ServerApi(config.serverUrl)
    private val key = SigningKey(state.seed)
    private val random = SecureRandom()

    /** This wallet's account id, which is also its address for receiving bonds. */
    val accountId: Bytes get() = key.id

    val currency: String get() = state.currency

    val isSetUp: Boolean get() = state.registered && state.issuerKey != null

    suspend fun balance(): Long = lock.withLock { state.held.values.sumOf { it.amount } }

    suspend fun bonds(): List<BondChain> = lock.withLock { state.held.values.toList() }

    suspend fun pendingSyncCount(): Int = lock.withLock { state.unsynced.size }

    /** Registers the wallet with the server. Needs a connection once; afterwards offline is fine. */
    suspend fun setUp() = lock.withLock {
        if (state.issuerKey == null) {
            val issuer = api.issuer()
            config.issuerPublicKey?.let {
                if (!it.contentEquals(issuer.publicKey)) throw PaymentException("server issuer key does not match the pinned key")
            }
            state.issuerKey = issuer.publicKey
            state.currency = issuer.currency
        }
        if (!state.registered) {
            api.register(key)
            state.registered = true
        }
        save()
    }

    /** Pays real money in through the server and stores the minted bonds. */
    suspend fun load(amount: Long, paymentToken: String): Long = lock.withLock {
        val issuer = issuerKey()
        val minted = api.load(key, amount, paymentToken)
        minted.forEach { it.verify(issuer, nowSeconds()) }
        minted.forEach { addHeld(it) }
        save()
        minted.sumOf { it.amount }
    }

    fun requestPayment(amount: Long): PaymentRequest = PaymentRequest(accountId, amount, state.currency)

    /**
     * Signs bonds over to the requester. The bonds leave the wallet before the frames are
     * returned, so a crash can't leave us showing a payment for bonds we still think we own.
     * The payment can be shown again with [lastPayment] if the receiver missed it.
     */
    suspend fun pay(request: PaymentRequest): OutgoingPayment = lock.withLock {
        if (request.currency != state.currency) throw PaymentException("wallet holds ${state.currency}, not ${request.currency}")
        if (request.recipient == accountId) throw PaymentException("cannot pay yourself")

        val now = nowSeconds()
        val spendable = state.held.values.filter { !it.bond.isExpired(now) && it.hops.size < BondChain.MAX_HOPS }
        val picked = Denominations.pickExact(spendable, request.amount)
            ?: throw PaymentException(
                if (spendable.sumOf { it.amount } < request.amount) "not enough money" else "no exact change for this amount",
            )

        val sent = picked.map { it.transferTo(key, request.recipient, now) }
        for (chain in sent) {
            state.held.remove(chain.id)
            state.unsynced[chain.id] = chain
            state.seenHops[chain.id] = chain.hops.size
        }
        state.lastPayment = Payment(sent).encode()
        state.lastPaymentId = random.nextInt().toLong() and 0xffffffffL
        save()
        outgoing()!!
    }

    suspend fun lastPayment(): OutgoingPayment? = lock.withLock { outgoing() }

    /**
     * Accepts a scanned payment addressed to this wallet and returns the amount received.
     * Rejects anything already seen at the same or a later hop.
     */
    suspend fun receive(payload: ByteArray): Long = lock.withLock {
        val payment = Payment.decode(payload)
        try {
            payment.verifyFor(accountId, issuerKey(), nowSeconds())
        } catch (e: InvalidBondException) {
            throw PaymentException(e.message ?: "invalid payment")
        }
        for (c in payment.chains) {
            val seen = state.seenHops[c.id]
            if (seen != null && c.hops.size <= seen) throw PaymentException("bond ${c.id} was already received")
        }
        payment.chains.forEach { addHeld(it, queueSync = true) }
        save()
        payment.amount
    }

    /** Reports everything that moved offline. Bonds stay queued until the server has them. */
    suspend fun sync(): SyncSummary = lock.withLock {
        if (state.unsynced.isEmpty()) return@withLock SyncSummary(0, emptyList(), emptyList())
        val batch = SyncBatch.create(key, state.unsynced.values.toList(), nowSeconds())
        val result = api.sync(batch.encode())
        state.unsynced.clear()
        save()
        SyncSummary(result.accepted, result.rejected, result.doubleSpends)
    }

    /**
     * Swaps every bond in the wallet for freshly minted ones. Do this before bonds expire,
     * and for bonds that have reached the hop limit.
     */
    suspend fun refresh(): Long = lock.withLock {
        val issuer = issuerKey()
        val reported = (state.unsynced.values + state.held.values).distinctBy { it.id }
        val fresh = api.refresh(SyncBatch.create(key, reported.take(SyncBatch.MAX_CHAINS), nowSeconds()).encode())
        fresh.forEach { it.verify(issuer, nowSeconds()) }
        state.unsynced.clear()
        state.held.clear()
        fresh.forEach { addHeld(it) }
        save()
        fresh.sumOf { it.amount }
    }

    /**
     * A signed sync batch for a relay to carry, or null if there is nothing to report.
     * Relays are one-way, so this doesn't clear the queue; the next [sync] does, and the
     * server ignores anything it already has.
     */
    suspend fun relayPacket(): ByteArray? = lock.withLock {
        if (state.unsynced.isEmpty()) null
        else SyncBatch.create(key, state.unsynced.values.take(SyncBatch.MAX_CHAINS), nowSeconds()).encode()
    }

    private fun outgoing(): OutgoingPayment? {
        val bytes = state.lastPayment ?: return null
        val payment = Payment.decode(bytes)
        return OutgoingPayment(payment.amount, QrFrames.encode(bytes, state.lastPaymentId, config.qrFrameBytes))
    }

    private fun addHeld(chain: BondChain, queueSync: Boolean = false) {
        state.held[chain.id] = chain
        state.seenHops[chain.id] = maxOf(state.seenHops[chain.id] ?: 0, chain.hops.size)
        if (queueSync) state.unsynced[chain.id] = chain
    }

    private fun issuerKey() = state.issuerKey ?: throw PaymentException("wallet is not set up yet")

    private fun save() = store.write(state.encode())

    companion object {
        @Volatile
        private var instance: QuantaPay? = null

        fun get(context: Context, config: QuantaPayConfig): QuantaPay =
            instance ?: synchronized(this) {
                instance ?: open(context.applicationContext, config).also { instance = it }
            }

        private fun open(context: Context, config: QuantaPayConfig): QuantaPay {
            val store = SecureStore(context, "wallet")
            val state = store.read()?.let(WalletState::decode)
                ?: WalletState(seed = MlDsa.generate().seedBytes(), issuerKey = config.issuerPublicKey)
                    .also { store.write(it.encode()) }
            return QuantaPay(config, store, state)
        }
    }
}
