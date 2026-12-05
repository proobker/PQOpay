package com.pqopay.app

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.IOException
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pqopay.app.ui.formatMoney
import com.pqopay.core.BondChain
import com.pqopay.core.PaymentRequest
import com.pqopay.core.SyncReceipt
import com.pqopay.sdk.OutgoingPayment
import com.pqopay.sdk.PqoPay
import com.pqopay.sdk.PqoPayConfig
import com.pqopay.sdk.RelayHub
import com.pqopay.sdk.ServerException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/** Bonds of one denomination, for the home screen ledger. */
data class BondGroup(val amount: Long, val count: Int, val daysLeft: Int)

data class WalletUi(
    val ready: Boolean = false,
    val setupFailed: Boolean = false,
    val balance: Long = 0,
    val currency: String = "NPR",
    val groups: List<BondGroup> = emptyList(),
    val pendingSync: Int = 0,
    val expiringSoon: Int = 0,
    val worn: Int = 0,
    val busy: String? = null,
    val message: String? = null,
)

class WalletViewModel(app: Application) : AndroidViewModel(app) {
    private val wallet = PqoPay.get(app, PqoPayConfig(BuildConfig.SERVER_URL))
    private val hub = RelayHub(
        app,
        join = BuildConfig.RELAY_HUB_PASSWORD.takeIf { it.isNotEmpty() }?.let { RelayHub.Join(RelayHub.HUB_SSID_PREFIX, it) },
    )
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private var triedRelayThisSession = false

    private val _ui = MutableStateFlow(WalletUi())
    val ui: StateFlow<WalletUi> = _ui

    val accountId: String get() = wallet.accountId.toHex()

    private var messageJob: Job? = null

    init {
        setUp()
        relayIfOffline()
    }

    fun setUp() {
        viewModelScope.launch {
            if (!wallet.isSetUp) {
                val ok = work("Connecting") { wallet.setUp(); null }
                _ui.update { it.copy(setupFailed = !ok) }
            }
            refreshUi()
        }
    }

    // There's no card form yet; the dev server accepts any "dev_" token.
    fun load(amount: Long) = action("Adding money") {
        wallet.load(amount, "dev_" + UUID.randomUUID())
        "Added ${money(amount)}"
    }

    /** Syncs with the server, or with no internet hands the report to a relay hub instead. */
    fun sync() = action("Syncing") {
        val r = try {
            wallet.sync()
        } catch (e: IOException) {
            if (e is ServerException || wallet.pendingSyncCount() == 0) throw e
            return@action "No internet. " + sendToHub()
        }
        when {
            r.doubleSpends.isNotEmpty() -> "Synced. ${r.doubleSpends.size} bond(s) were spent twice by the sender"
            r.accepted == 0 -> "Already up to date"
            else -> "Synced ${r.accepted} bond(s)"
        }
    }

    /**
     * No internet: hand the pending report to a PQRelay hub on this Wi-Fi. The hub forwards
     * it to the server; the bonds stay queued here until the next online sync confirms.
     */
    fun relay() = action("Sending to the relay hub") { sendToHub() }

    /**
     * Hands the report to the hub and, if its firmware keeps server receipts, waits there
     * for the server's signed answer, also collecting answers to earlier hand-offs. A
     * receipt settles the payments just like an online sync, without needing internet.
     */
    private suspend fun sendToHub(): String {
        _ui.update { it.copy(busy = "Looking for a relay hub") }
        val earlier = wallet.awaitingReceipts()
        val packet = wallet.relayPacket()
        if (packet == null && earlier.isEmpty()) return "Nothing waiting to sync"
        val awaiting = earlier + listOfNotNull(packet?.let(SyncReceipt::packetHash))
        val d = hub.deliver(packet, awaiting.map { it.toByteArray() }) { q ->
            _ui.update { it.copy(busy = "Handed to the hub (${q.bytes / 1024} KB) · waiting for the server") }
        }

        var confirmed = 0
        var doubleSpent = 0
        for (r in d.receipts) wallet.applyReceipt(r)?.let { confirmed++; doubleSpent += it.doubleSpends.size }
        val left = wallet.pendingSyncCount()
        val q = d.queued
        return when {
            doubleSpent > 0 -> "Server answered through the hub: $doubleSpent bond(s) were spent twice by the sender"
            confirmed > 0 && left == 0 -> "Delivered. The server confirmed it through the hub"
            confirmed > 0 -> "Partly confirmed through the hub; $left still waiting"
            q == null -> "No answer from the server yet"
            d.hubSupportsReceipts -> "Handed to the relay hub (${q.bytes / 1024} KB). No answer from the server yet; " +
                "it's confirmed at the hub next time, or when you're online"
            else -> "Handed to the relay hub (${q.bytes / 1024} KB)" + (q.waitingOnHub?.let { " · $it on the hub" } ?: "") +
                ". It reaches the server once the hub forwards it"
        }
    }

    /**
     * Opening the app offline with payments waiting: try a nearby hub once per session.
     * Android asks before joining, so this never connects without a tap.
     */
    private fun relayIfOffline() {
        if (triedRelayThisSession || hasInternet()) return
        viewModelScope.launch {
            if (wallet.pendingSyncCount() == 0) return@launch
            triedRelayThisSession = true
            work("Sending to the relay hub") { sendToHub() }
            refreshUi()
        }
    }

    private fun hasInternet(): Boolean {
        val caps = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun refresh() = action("Swapping bonds") {
        "Swapped for ${money(wallet.refresh())} in new bonds"
    }

    fun request(amount: Long): PaymentRequest = wallet.requestPayment(amount)

    suspend fun pay(request: PaymentRequest): OutgoingPayment = wallet.pay(request).also { refreshUi() }

    suspend fun lastPayment() = wallet.lastPayment()

    suspend fun receive(payload: ByteArray): Long = wallet.receive(payload).also { refreshUi() }

    fun money(minor: Long) = formatMoney(minor, wallet.currency)

    private fun action(label: String, block: suspend () -> String?) {
        viewModelScope.launch {
            work(label, block)
            refreshUi()
        }
    }

    /** Runs [block] under a busy label, then briefly shows its result or error. */
    private suspend fun work(label: String, block: suspend () -> String?): Boolean {
        _ui.update { it.copy(busy = label) }
        val result = runCatching { block() }
        _ui.update { it.copy(busy = null) }
        flash(result.fold({ it }, { friendly(it) }))
        return result.isSuccess
    }

    private fun flash(text: String?) {
        messageJob?.cancel()
        _ui.update { it.copy(message = text) }
        if (text != null) {
            messageJob = viewModelScope.launch {
                delay(4_000)
                _ui.update { it.copy(message = null) }
            }
        }
    }

    private suspend fun refreshUi() {
        val now = System.currentTimeMillis() / 1000
        val bonds = wallet.bonds()
        val groups = bonds.groupBy { it.amount }
            .map { (amount, list) -> BondGroup(amount, list.size, daysLeft(list.minOf { it.bond.expiresAt }, now)) }
            .sortedByDescending { it.amount }
        _ui.update {
            it.copy(
                ready = wallet.isSetUp,
                balance = bonds.sumOf { b -> b.amount },
                currency = wallet.currency,
                groups = groups,
                pendingSync = wallet.pendingSyncCount(),
                expiringSoon = bonds.count { b -> b.bond.expiresAt - now < 5 * DAY },
                worn = bonds.count { b -> b.hops.size >= BondChain.MAX_HOPS },
            )
        }
    }

    private fun daysLeft(expiresAt: Long, now: Long) = ((expiresAt - now + DAY / 2) / DAY).toInt().coerceAtLeast(0)

    private companion object {
        const val DAY = 86_400L
    }
}

fun friendly(e: Throwable): String = when (e) {
    is java.net.ConnectException, is java.net.SocketTimeoutException, is java.net.UnknownHostException ->
        "Can't reach the server"
    else -> e.message ?: "Something went wrong"
}
