package com.pqopay.sdk

import android.content.Context
import com.pqopay.core.Bond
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
    // Pin this in release builds; otherwise the first server the wallet reaches is trusted.
    val issuerPublicKey: ByteArray? = null,
    val qrFrameBytes: Int = QrFrames.DEFAULT_FRAME_BYTES,
    // Offline demo: the phone mints with this shared issuer seed instead of asking a server. Demo money only.
    val offlineIssuerSeed: ByteArray? = null,
)

class PaymentException(message: String) : Exception(message)

class OutgoingPayment(val amount: Long, val frames: List<String>)

class SyncSummary(val accepted: Int, val rejected: List<String>, val doubleSpends: List<String>)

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
    private val offlineIssuer = config.offlineIssuerSeed?.let(::SigningKey)

    val accountId: Bytes get() = key.id

    val currency: String get() = state.currency

    val isSetUp: Boolean get() = state.registered && state.issuerKey != null && (offlineIssuer != null || state.transportKey != null)

    suspend fun balance(): Long = lock.withLock { state.held.values.sumOf { it.amount } }

    suspend fun bonds(): List<BondChain> = lock.withLock { state.held.values.toList() }

    suspend fun pendingSyncCount(): Int = lock.withLock { state.unsynced.size }

    suspend fun setUp() = lock.withLock {
        if (offlineIssuer != null) {
            state.issuerKey = offlineIssuer.publicKey
            state.registered = true
            return@withLock save()
        }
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

    suspend fun load(amount: Long, paymentToken: String): Long = lock.withLock {
        val issuer = issuerKey()
        val minted = if (offlineIssuer != null) {
            Denominations.split(amount).map { BondChain(Bond.mint(offlineIssuer, accountId, it, state.currency, nowSeconds())) }
        } else {
            online { api.load(key, kem, transportKey(), amount, paymentToken) }
        }
        minted.forEach { it.verify(issuer, nowSeconds()) }
        minted.forEach { addHeld(it) }
        save()
        minted.sumOf { it.amount }
    }

    fun requestPayment(amount: Long): PaymentRequest = PaymentRequest(accountId, amount, state.currency)

    suspend fun pay(request: PaymentRequest): OutgoingPayment = lock.withLock {
        if (request.currency != state.currency) throw PaymentException("wallet holds ${state.currency}, not ${request.currency}")
        if (request.recipient == accountId) throw PaymentException("cannot pay yourself")

        val now = nowSeconds()
        val spendable = state.held.values.filter { !it.bond.isExpired(now) && it.hops.size < BondChain.MAX_HOPS }
        val picked = Denominations.pickExact(spendable, request.amount)
            ?: throw PaymentException(
                if (spendable.sumOf { it.amount } < request.amount) "not enough money" else "no exact change for this amount",
            )

        // Bonds leave the wallet before the frames are shown, so a crash can't leave them spendable twice.
        val sent = picked.map { it.transferTo(key, request.recipient, now) }
        for (chain in sent) {
            state.held.remove(chain.id)
            if (offlineIssuer == null) state.unsynced[chain.id] = chain
            state.seenHops[chain.id] = chain.hops.size
        }
        state.lastPayment = Payment(sent).encode()
        state.lastPaymentId = random.nextInt().toLong() and 0xffffffffL
        save()
        outgoing()!!
    }

    suspend fun lastPayment(): OutgoingPayment? = lock.withLock { outgoing() }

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
        payment.chains.forEach { addHeld(it, queueSync = offlineIssuer == null) }
        save()
        payment.amount
    }

    suspend fun sync(): SyncSummary = lock.withLock {
        if (state.unsynced.isEmpty()) return@withLock SyncSummary(0, emptyList(), emptyList())
        val result = online { api.sync(kem, sealedBatch(state.unsynced.values.toList(), Sealed.SYNC_REQUEST)) }
        state.unsynced.clear()
        save()
        relayed.clear()
        relayedStore.write(relayed.encode())
        SyncSummary(result.accepted, result.rejected, result.doubleSpends)
    }

    suspend fun refresh(): Long = lock.withLock {
        val issuer = issuerKey()
        val reported = (state.unsynced.values + state.held.values).distinctBy { it.id }
        val result = online { api.refresh(kem, sealedBatch(reported.take(SyncBatch.MAX_CHAINS), Sealed.REFRESH_REQUEST)) }
        result.fresh.forEach { it.verify(issuer, nowSeconds()) }
        for (id in result.retired) {
            state.held.remove(id)
            state.unsynced.remove(id)
        }
        reported.forEach { state.unsynced.remove(it.id) }
        result.fresh.forEach { addHeld(it) }
        save()
        result.fresh.sumOf { it.amount }
    }

    suspend fun relayPacket(): ByteArray? = lock.withLock {
        if (state.unsynced.isEmpty()) return@withLock null
        val chains = state.unsynced.values.take(SyncBatch.MAX_CHAINS)
        val packet = sealedBatch(chains, Sealed.SYNC_REQUEST)
        relayed.add(SyncReceipt.packetHash(packet), chains, nowSeconds())
        relayedStore.write(relayed.encode())
        packet
    }

    suspend fun awaitingReceipts(): List<Bytes> = lock.withLock { relayed.hashes() }

    suspend fun applyReceipt(bytes: ByteArray): SyncSummary? = lock.withLock {
        val receipt = runCatching { SyncReceipt.decode(bytes) }.getOrNull() ?: return@withLock null
        if (receipt.account != accountId || !receipt.verify(issuerKey())) return@withLock null
        val sent = relayed.remove(receipt.packetHash) ?: return@withLock null
        for ((id, hops) in sent) {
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
