package com.pqopay.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pqopay.core.PaymentRequest
import com.pqopay.sdk.OutgoingPayment
import com.pqopay.sdk.PqoPay
import com.pqopay.sdk.PqoPayConfig
import com.pqopay.sdk.RelayUploader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class WalletUi(
    val ready: Boolean = false,
    val balance: Long = 0,
    val currency: String = "USD",
    val bondCount: Int = 0,
    val pendingSync: Int = 0,
    val busy: Boolean = false,
    val message: String? = null,
)

class WalletViewModel(app: Application) : AndroidViewModel(app) {
    private val wallet = PqoPay.get(app, PqoPayConfig(BuildConfig.SERVER_URL))
    private val relay = RelayUploader(app)

    private val _ui = MutableStateFlow(WalletUi())
    val ui: StateFlow<WalletUi> = _ui

    val accountId: String get() = wallet.accountId.toHex()

    init {
        viewModelScope.launch {
            if (!wallet.isSetUp) run("Setting up") {
                wallet.setUp()
                _ui.update { it.copy(message = null) }
            }
            refreshUi()
        }
    }

    // There's no card form yet; the dev server accepts any "dev_" token.
    fun load(amount: Long) = launch("Loading") {
        wallet.load(amount, "dev_" + UUID.randomUUID())
        "Loaded ${formatMoney(amount, wallet.currency)}"
    }

    fun sync() = launch("Syncing") {
        val r = wallet.sync()
        buildString {
            append("Synced ${r.accepted} bonds")
            if (r.doubleSpends.isNotEmpty()) append(", ${r.doubleSpends.size} double spends flagged")
        }
    }

    fun refresh() = launch("Refreshing") {
        "Swapped for ${formatMoney(wallet.refresh(), wallet.currency)} in fresh bonds"
    }

    fun sendToRelay() = launch("Looking for a relay") {
        val packet = wallet.relayPacket() ?: return@launch "Nothing to send"
        relay.upload(packet)
        "Handed ${packet.size / 1024} KB to a relay"
    }

    fun request(amount: Long): PaymentRequest = wallet.requestPayment(amount)

    suspend fun pay(qrText: String): OutgoingPayment {
        val result = wallet.pay(PaymentRequest.fromQrText(qrText))
        refreshUi()
        return result
    }

    suspend fun lastPayment() = wallet.lastPayment()

    suspend fun receive(payload: ByteArray): Long {
        val amount = wallet.receive(payload)
        refreshUi()
        return amount
    }

    fun clearMessage() = _ui.update { it.copy(message = null) }

    private fun launch(label: String, block: suspend () -> String) {
        viewModelScope.launch {
            run(label) { _ui.update { it.copy(message = block()) } }
            refreshUi()
        }
    }

    private suspend fun run(label: String, block: suspend () -> Unit) {
        _ui.update { it.copy(busy = true, message = "$label…") }
        try {
            block()
        } catch (e: Exception) {
            _ui.update { it.copy(message = e.message ?: e.javaClass.simpleName) }
        } finally {
            _ui.update { it.copy(busy = false) }
        }
    }

    private suspend fun refreshUi() {
        _ui.update {
            it.copy(
                ready = wallet.isSetUp,
                balance = wallet.balance(),
                currency = wallet.currency,
                bondCount = wallet.bonds().size,
                pendingSync = wallet.pendingSyncCount(),
            )
        }
    }
}

fun formatMoney(minor: Long, currency: String) = "%s %d.%02d".format(currency, minor / 100, minor % 100)

/** "12.5" -> 1250. Returns null for anything that isn't a positive amount. */
fun parseMoney(text: String): Long? {
    val m = Regex("""(\d{1,9})(?:\.(\d{1,2}))?""").matchEntire(text.trim()) ?: return null
    val whole = m.groupValues[1].toLong()
    val cents = m.groupValues[2].padEnd(2, '0').toLong()
    return (whole * 100 + cents).takeIf { it > 0 }
}
