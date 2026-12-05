package com.pqopay.sdk

import android.content.Context
import com.pqopay.core.BondChain
import com.pqopay.core.Bytes
import com.pqopay.core.Chunks
import com.pqopay.core.Denominations
import com.pqopay.core.InvalidBondException
import com.pqopay.core.Payment
import com.pqopay.core.PaymentRequest
import com.pqopay.core.QrFrames
import com.pqopay.core.Sealed
import com.pqopay.core.SyncBatch
import com.pqopay.core.SyncReceipt
import com.pqopay.core.TransportKey
import com.pqopay.core.crypto.KemKey
import com.pqopay.core.crypto.MlDsa
import com.pqopay.core.crypto.SealedBox
import com.pqopay.core.crypto.SigningKey
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.SecureRandom

class PqoPayConfig(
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
 * Anything that moved offline is queued and reported by [sync] when online. When there is
 * no connection, [relayPacket] gives the same report sealed for the server, for whatever
 * relay link the host app provides.
 */
class PqoPay private constructor(
    private val config: PqoPayConfig,
    private val store: SecureStore,
    private var state: WalletState,
    private val relayedStore: SecureStore,
) {
    private val relayed: RelayedPackets = RelayedPackets.decode(relayedStore.read())
    private val lock = Mutex()
    private val api = ServerApi(config.serverUrl)
    private val key = SigningKey(state.seed)
    private val kem = KemKey(state.kemSeed)
    private val random = SecureRandom()

    /** This wallet's account id, which is also its address for receiving bonds. */
    val accountId: Bytes get() = key.id

    val currency: String get() = state.currency

    val isSetUp: Boolean get() = state.registered && state.issuerKey != null && state.transportKey != null

    suspend fun balance(): Long = lock.withLock { state.held.values.sumOf { it.amount } }

    suspend fun bonds(): List<BondChain> = lock.withLock { state.held.values.toList() }

    suspend fun pendingSyncCount(): Int = lock.withLock { state.unsynced.size }

    /** Registers the wallet with the server. Needs a connection once; afterwards offline is fine. */
    suspend fun setUp() = lock.withLock {
        if (state.issuerKey == null || state.transportKey == null) {
            val issuer = api.issuer()
            val trusted = config.issuerPublicKey ?: state.issuerKey ?: issuer.publicKey
            if (!trusted.contentEquals(issuer.publicKey)) throw PaymentException("server issuer key does not match the pinned key")
            if (!TransportKey.verify(trusted, issuer.transportKey, issuer.transportKeySignature)) {
                throw PaymentException("server encryption key is not signed by the issuer")
            }
            state.issuerKey = issuer.publicKey
            state.transportKey = issuer.transportKey
            state.currency = issuer.currency
        }
        if (!state.registered) {
            api.register(key, kem)
            state.registered = true
        }
        save()
    }

    /** Pays real money in through the server and stores the minted bonds. */
    suspend fun load(amount: Long, paymentToken: String): Long = lock.withLock {
        val issuer = issuerKey()
        val minted = online { api.load(key, kem, transportKey(), amount, paymentToken) }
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
        val result = online { api.sync(kem, sealedBatch(state.unsynced.values.toList(), Sealed.SYNC_REQUEST)) }
        state.unsynced.clear()
        save()
        relayed.clear()   // that report covered everything relays were carrying
        relayedStore.write(relayed.encode())
        SyncSummary(result.accepted, result.rejected, result.doubleSpends)
    }

    /**
     * Swaps the wallet's bonds for freshly minted ones. Do this before bonds expire, and for
     * bonds that have reached the hop limit. Only bonds the server confirms it cashed in
     * leave the wallet; anything it didn't recognise stays put.
     */
    suspend fun refresh(): Long = lock.withLock {
        val issuer = issuerKey()
        val reported = (state.unsynced.values + state.held.values).distinctBy { it.id }
        val result = online { api.refresh(kem, sealedBatch(reported.take(SyncBatch.MAX_CHAINS), Sealed.REFRESH_REQUEST)) }
        result.fresh.forEach { it.verify(issuer, nowSeconds()) }
        for (id in result.retired) {
            state.held.remove(id)
            state.unsynced.remove(id)
        }
        // Received bonds are reported as part of the refresh, so they no longer need syncing.
        reported.forEach { state.unsynced.remove(it.id) }
        result.fresh.forEach { addHeld(it) }
        save()
        result.fresh.sumOf { it.amount }
    }

    /**
     * The pending sync report, signed and sealed to the server, for a relay to carry to
     * POST /v1/sync. Relays can't read or alter it. Returns null if there is nothing to
     * report. Relays are one-way, so this doesn't clear the queue; the next [sync] does,
     * and the server ignores anything it already has.
     */
    suspend fun relayPacket(): ByteArray? = lock.withLock {
        if (state.unsynced.isEmpty()) return@withLock null
        val chains = state.unsynced.values.take(SyncBatch.MAX_CHAINS)
        val packet = sealedBatch(chains, Sealed.SYNC_REQUEST)
        relayed.add(SyncReceipt.packetHash(packet), chains, nowSeconds())
        relayedStore.write(relayed.encode())
        packet
    }

    /** Hashes of packets given to relays that no server receipt has answered yet. */
    suspend fun awaitingReceipts(): List<Bytes> = lock.withLock { relayed.hashes() }

    /**
     * Takes a [SyncReceipt] a relay brought back. Only a receipt signed by the issuer, for
     * this account and for a packet this wallet handed out, counts; then whatever that
     * packet reported leaves the sync queue, just as an online [sync] would. Returns null
     * for anything else (forged, someone else's, or already applied).
     */
    suspend fun applyReceipt(bytes: ByteArray): SyncSummary? = lock.withLock {
        val receipt = runCatching { SyncReceipt.decode(bytes) }.getOrNull() ?: return@withLock null
        if (receipt.account != accountId || !receipt.verify(issuerKey())) return@withLock null
        val sent = relayed.remove(receipt.packetHash) ?: return@withLock null
        for ((id, hops) in sent) {
            // Leave it queued if it moved again since: the newer hops weren't in that packet.
            val now = state.unsynced[id] ?: continue
            if (now.hops.size <= hops) state.unsynced.remove(id)
        }
        save()
        relayedStore.write(relayed.encode())
        SyncSummary(receipt.accepted, List(receipt.rejected) { "rejected by the server" }, receipt.doubleSpends.map { it.toHex() })
    }

    private fun sealedBatch(chains: List<BondChain>, context: String): ByteArray =
        SealedBox.seal(transportKey(), SyncBatch.create(key, chains, nowSeconds()).encode(), context)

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

    /**
     * Runs a server call, registering again first if the server has lost track of this
     * account (a fresh database, for instance) and retrying once.
     */
    private suspend fun <T> online(call: suspend () -> T): T = try {
        call()
    } catch (e: ServerException) {
        if (e.status != 401 || e.message != "unknown account") throw e
        api.register(key, kem)
        state.registered = true
        save()
        call()
    }

    private fun issuerKey() = state.issuerKey ?: throw PaymentException("wallet is not set up yet")

    private fun transportKey() = state.transportKey ?: throw PaymentException("wallet is not set up yet")

    private fun save() = store.write(state.encode())

    companion object {
        @Volatile
        private var instance: PqoPay? = null

        fun get(context: Context, config: PqoPayConfig): PqoPay =
            instance ?: synchronized(this) {
                instance ?: open(context.applicationContext, config).also { instance = it }
            }

        private fun open(context: Context, config: PqoPayConfig): PqoPay {
            val store = SecureStore(context, "wallet")
            val relayedStore = SecureStore(context, "relayed")
            val state = store.read()?.let(WalletState::decode)
                ?: WalletState(
                    seed = MlDsa.generate().seedBytes(),
                    kemSeed = KemKey.generate().seedBytes(),
                    issuerKey = config.issuerPublicKey,
                )
                    .also { store.write(it.encode()) }
            return PqoPay(config, store, state, relayedStore)
        }
    }
}
