package com.pqopay.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import com.pqopay.app.ui.Slab
import com.pqopay.core.Chunks
import com.pqopay.core.PaymentRequest
import com.pqopay.core.QrFrames
import com.pqopay.sdk.QrCodes
import kotlinx.coroutines.launch

private sealed interface ReceiveStep {
    data object EnterAmount : ReceiveStep
    data class ShowCode(val request: PaymentRequest) : ReceiveStep
    data class Scan(val request: PaymentRequest) : ReceiveStep
    data class Done(val amount: Long?, val error: String?) : ReceiveStep
}

@Composable
fun ReceiveScreen(vm: WalletViewModel, currency: String, onExit: () -> Unit) {
    var step by remember { mutableStateOf<ReceiveStep>(ReceiveStep.EnterAmount) }

    when (val s = step) {
        ReceiveStep.EnterAmount -> AmountScreen(
            title = "Receive",
            hint = "The payer needs bonds that add up to exactly this",
            action = "Show code",
            currency = currency,
            onBack = onExit,
        ) { step = ReceiveStep.ShowCode(vm.request(it)) }

        is ReceiveStep.ShowCode -> Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            BackBar("Receive") { step = ReceiveStep.EnterAmount }
            Column(Modifier.weight(1f).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(8.dp))
                Amount(s.request.amount, s.request.currency, MaterialTheme.typography.displayMedium)
                Spacer(Modifier.height(4.dp))
                Text("Step 1 of 2 · let the payer scan this", style = MaterialTheme.typography.bodyMedium, color = Ink.inkSoft)
                Spacer(Modifier.height(28.dp))
                QrPanel(s.request.toQrText())
            }
            Slab(
                "They've scanned it",
                { step = ReceiveStep.Scan(s.request) },
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
            )
        }

        is ReceiveStep.Scan -> ScanPayment(vm, onBack = { step = ReceiveStep.ShowCode(s.request) }) { amount, error ->
            step = ReceiveStep.Done(amount, error)
        }

        is ReceiveStep.Done -> ResultScreen(
            ok = s.amount != null,
            headline = if (s.amount != null) "Received" else "Payment refused",
            amount = s.amount,
            currency = currency,
            detail = s.error ?: "The bonds are in your wallet. They'll be reported next time you sync.",
            onClose = onExit,
        )
    }
}

@Composable
private fun ScanPayment(vm: WalletViewModel, onBack: () -> Unit, onResult: (Long?, String?) -> Unit) {
    val assembler = remember { Chunks.Assembler() }
    var progress by remember { mutableFloatStateOf(0f) }
    var seen by remember { mutableStateOf("Waiting for the payer's code") }
    var finished by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        BackBar("Receive", onBack)
        Column(Modifier.weight(1f).padding(horizontal = 24.dp)) {
            Text("Step 2 of 2 · scan the payer's moving code", style = MaterialTheme.typography.bodyMedium, color = Ink.inkSoft)
            Spacer(Modifier.height(16.dp))
            QrScanner(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(18.dp))) { text ->
                if (finished || !QrFrames.isFrame(text)) return@QrScanner
                if (runCatching { assembler.add(QrFrames.decode(text)) }.getOrDefault(false)) {
                    progress = assembler.received.toFloat() / assembler.total
                    seen = "${assembler.received} of ${assembler.total} parts"
                }
                if (assembler.isComplete) {
                    finished = true
                    scope.launch {
                        runCatching { vm.receive(assembler.payload()) }
                            .onSuccess { onResult(it, null) }
                            .onFailure { onResult(null, friendly(it)) }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Progress(progress)
            Spacer(Modifier.height(8.dp))
            Text(seen, style = MaterialTheme.typography.bodyMedium, color = Ink.inkSoft)
            Spacer(Modifier.height(16.dp))
            Note("Hold steady about 20 cm away. Parts can arrive in any order.")
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
fun QrPanel(text: String, modifier: Modifier = Modifier) {
    val bitmap = remember(text) { QrCodes.render(text, 720).asImageBitmap() }
    Box(
        modifier
            .fillMaxWidth(0.86f)
            .aspectRatio(1f)
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White)
            .padding(14.dp),
    ) {
        Image(bitmap, contentDescription = "QR code", modifier = Modifier.fillMaxSize())
    }
}

@Composable
fun ResultScreen(ok: Boolean, headline: String, amount: Long?, currency: String, detail: String, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize().navigationBarsPadding().padding(24.dp)) {
        Spacer(Modifier.weight(1f))
        Eyebrow(headline, color = if (ok) Ink.green else Ink.rust)
        Spacer(Modifier.height(10.dp))
        if (amount != null) Amount(amount, currency, MaterialTheme.typography.displayLarge)
        Spacer(Modifier.height(14.dp))
        Text(detail, style = MaterialTheme.typography.bodyLarge, color = Ink.inkSoft)
        Spacer(Modifier.weight(1.4f))
        Slab("Done", onClose, Modifier.fillMaxWidth())
    }
}
