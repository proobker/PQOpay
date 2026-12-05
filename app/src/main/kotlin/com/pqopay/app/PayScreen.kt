package com.pqopay.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.pqopay.app.ui.Amount
import com.pqopay.app.ui.BackBar
import com.pqopay.app.ui.Eyebrow
import com.pqopay.app.ui.Ink
import com.pqopay.app.ui.Note
import com.pqopay.app.ui.Progress
import com.pqopay.app.ui.Rule
import com.pqopay.app.ui.Slab
import com.pqopay.app.ui.TextLink
import com.pqopay.app.ui.shortId
import com.pqopay.core.PaymentRequest
import com.pqopay.sdk.OutgoingPayment
import com.pqopay.sdk.QrCodes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private sealed interface PayStep {
    data object Scan : PayStep
    data class Confirm(val request: PaymentRequest) : PayStep
    data class Show(val payment: OutgoingPayment) : PayStep
}

@Composable
fun PayScreen(vm: WalletViewModel, currency: String, balance: Long, onExit: () -> Unit) {
    var step by remember { mutableStateOf<PayStep>(PayStep.Scan) }
    val scope = rememberCoroutineScope()

    when (val s = step) {
        PayStep.Scan -> Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            BackBar("Pay", onExit)
            Column(Modifier.weight(1f).padding(horizontal = 24.dp)) {
                Text("Scan the code on the receiver's phone", style = MaterialTheme.typography.bodyMedium, color = Ink.inkSoft)
                Spacer(Modifier.height(16.dp))
                QrScanner(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(18.dp))) { text ->
                    if (step != PayStep.Scan || !text.startsWith(PaymentRequest.PREFIX)) return@QrScanner
                    runCatching { PaymentRequest.fromQrText(text) }.onSuccess { step = PayStep.Confirm(it) }
                }
                Spacer(Modifier.height(20.dp))
                TextLink("Show my last payment again", {
                    scope.launch { vm.lastPayment()?.let { step = PayStep.Show(it) } }
                })
            }
        }

        is PayStep.Confirm -> Confirm(vm, s.request, balance, onBack = { step = PayStep.Scan }) { step = PayStep.Show(it) }

        is PayStep.Show -> Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            BackBar("Pay", onExit)
            Column(Modifier.weight(1f).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Amount(s.payment.amount, currency, MaterialTheme.typography.displayMedium)
                Spacer(Modifier.height(4.dp))
                Text("Hold this up until their phone says received", style = MaterialTheme.typography.bodyMedium, color = Ink.inkSoft)
                Spacer(Modifier.height(24.dp))
                CyclingQr(s.payment.frames)
            }
            Slab("Done", onExit, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp))
        }
    }
}

@Composable
private fun Confirm(
    vm: WalletViewModel,
    request: PaymentRequest,
    balance: Long,
    onBack: () -> Unit,
    onPaid: (OutgoingPayment) -> Unit,
) {
    var error by remember { mutableStateOf<String?>(null) }
    var paying by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        BackBar("Pay", onBack)
        Column(Modifier.weight(1f).padding(horizontal = 24.dp)) {
            Spacer(Modifier.height(32.dp))
            Eyebrow("You're paying")
            Spacer(Modifier.height(6.dp))
            Amount(request.amount, request.currency, MaterialTheme.typography.displayLarge)
            Spacer(Modifier.height(32.dp))
            Rule()
            Line("To", shortId(request.recipient.toHex()))
            Rule()
            Line("Balance after", vm.money((balance - request.amount).coerceAtLeast(0)))
            Rule()
            error?.let {
                Spacer(Modifier.height(20.dp))
                Note(it, warn = true)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Slab("Cancel", onBack, Modifier.weight(1f), primary = false)
            Slab(
                if (paying) "Signing…" else "Pay",
                {
                    paying = true
                    scope.launch {
                        runCatching { vm.pay(request) }
                            .onSuccess(onPaid)
                            .onFailure {
                                error = friendly(it)
                                paying = false
                            }
                    }
                },
                Modifier.weight(1f),
                enabled = !paying && request.amount <= balance,
                fill = Ink.green,
            )
        }
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Ink.inkSoft, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Loops through the frames; the receiver picks them up in whatever order it catches them. */
@Composable
private fun CyclingQr(frames: List<String>) {
    val bitmaps = remember(frames) { frames.map { QrCodes.render(it, 900).asImageBitmap() } }
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(bitmaps) {
        while (true) {
            // A fixed beat can fall into step with the scanner's own and skip the same
            // frame every cycle; a little jitter makes every frame show up eventually.
            delay(FRAME_MS + kotlin.random.Random.nextLong(FRAME_JITTER_MS))
            index = (index + 1) % bitmaps.size
        }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White)
            .padding(12.dp),
    ) {
        Image(bitmaps[index], contentDescription = "Payment code", modifier = Modifier.fillMaxSize())
    }
    Spacer(Modifier.height(14.dp))
    Progress((index + 1f) / bitmaps.size)
    Spacer(Modifier.height(6.dp))
    Text("Part ${index + 1} of ${bitmaps.size}", style = MaterialTheme.typography.labelSmall, color = Ink.inkSoft)
}

private const val FRAME_MS = 180L
private const val FRAME_JITTER_MS = 140L
