package com.pqopay.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pqopay.app.ui.Amount
import com.pqopay.app.ui.Eyebrow
import com.pqopay.app.ui.Ink
import com.pqopay.app.ui.PrivacyLink
import com.pqopay.app.ui.Note
import com.pqopay.app.ui.Rule
import com.pqopay.app.ui.Slab
import com.pqopay.app.ui.TextLink
import com.pqopay.app.ui.Wordmark
import com.pqopay.app.ui.formatMoney
import com.pqopay.app.ui.shortId

@Composable
fun HomeScreen(vm: WalletViewModel, onReceive: () -> Unit, onPay: () -> Unit, onAddMoney: () -> Unit, onLock: () -> Unit) {
    val ui by vm.ui.collectAsState()

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Wordmark()
                Spacer(Modifier.weight(1f))
                Text(shortId(vm.accountId), style = MaterialTheme.typography.labelSmall, color = Ink.inkSoft)
                Spacer(Modifier.width(16.dp))
                TextLink("Lock", onLock, color = Ink.inkSoft)
            }

            Spacer(Modifier.height(48.dp))
            Eyebrow("Balance")
            Spacer(Modifier.height(6.dp))
            Amount(ui.balance, ui.currency, MaterialTheme.typography.displayLarge)

            Spacer(Modifier.height(10.dp))
            StatusLine(ui)

            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                TextLink("Add money", onAddMoney)
                TextLink("Sync", vm::sync)
                if (ui.pendingSync > 0) TextLink("Via relay", vm::relay)
                if (ui.groups.isNotEmpty()) TextLink("Swap for new", vm::refresh)
            }

            if (ui.setupFailed) {
                Spacer(Modifier.height(16.dp))
                Note("Couldn't reach the server to set up this wallet. Check the connection and try again.", warn = true)
                TextLink("Try again", vm::setUp)
            }
            if (ui.expiringSoon > 0 || ui.worn > 0) {
                Spacer(Modifier.height(16.dp))
                val why = buildList {
                    if (ui.expiringSoon > 0) add("${ui.expiringSoon} expire within 5 days")
                    if (ui.worn > 0) add("${ui.worn} can't be passed on again")
                }.joinToString(" and ")
                Note("Some bonds need swapping: $why. Swap them next time you're online.", warn = true)
            }

            Spacer(Modifier.height(36.dp))
            BondLedger(ui)
            Spacer(Modifier.height(16.dp))
            PrivacyLink()
            Spacer(Modifier.height(24.dp))
        }

        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Slab("Receive", onReceive, Modifier.weight(1f), primary = false, enabled = ui.ready)
            Slab("Pay", onPay, Modifier.weight(1f), enabled = ui.ready && ui.balance > 0)
        }
    }
}

@Composable
private fun StatusLine(ui: WalletUi) {
    val text = when {
        ui.busy != null -> "${ui.busy}…"
        ui.message != null -> ui.message
        !ui.ready -> "Not set up yet"
        ui.pendingSync > 0 -> "${ui.pendingSync} change${if (ui.pendingSync == 1) "" else "s"} waiting to sync"
        else -> "All synced"
    }
    val dot = when {
        ui.busy != null -> Ink.inkSoft
        ui.pendingSync > 0 && ui.message == null -> Ink.rust
        else -> Ink.green
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(RoundedCornerShape(4.dp)).background(dot))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Ink.inkSoft)
    }
}

@Composable
private fun BondLedger(ui: WalletUi) {
    Eyebrow("Bonds")
    Spacer(Modifier.height(10.dp))
    Rule()
    if (ui.groups.isEmpty()) {
        Text(
            "No bonds yet. Add money while you're online and it arrives as bonds you can spend offline.",
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.inkSoft,
            modifier = Modifier.padding(vertical = 18.dp),
        )
        return
    }
    for (g in ui.groups) {
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(formatMoney(g.amount, ui.currency), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text("× ${g.count}", style = MaterialTheme.typography.bodyMedium, color = Ink.inkSoft, modifier = Modifier.width(56.dp))
            Text(
                if (g.daysLeft <= 1) "today" else "${g.daysLeft} days",
                style = MaterialTheme.typography.bodyMedium,
                color = if (g.daysLeft <= 5) Ink.rust else Ink.inkSoft,
                textAlign = TextAlign.End,
                modifier = Modifier.width(72.dp),
            )
        }
        Rule()
    }
    Text(
        "Bonds expire 30 days after they're issued. Swap them while online to reset the clock.",
        style = MaterialTheme.typography.bodyMedium,
        color = Ink.inkSoft,
        modifier = Modifier.padding(top = 12.dp),
    )
}
