package com.quantapay.app

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.quantapay.core.Chunks
import com.quantapay.core.PaymentRequest
import com.quantapay.core.QrFrames
import com.quantapay.sdk.OutgoingPayment
import com.quantapay.sdk.QrCodes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(vm: WalletViewModel, onReceive: () -> Unit, onPay: () -> Unit) {
    val ui by vm.ui.collectAsState()
    var loadText by remember { mutableStateOf("") }
    val askBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) vm.sendToRelay()
    }

    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("QuantaPay", style = MaterialTheme.typography.headlineSmall)
        Text(formatMoney(ui.balance, ui.currency), style = MaterialTheme.typography.displaySmall)
        Text("${ui.bondCount} bonds · ${ui.pendingSync} waiting to sync", style = MaterialTheme.typography.bodySmall)
        Text("Account ${vm.accountId.take(12)}…", style = MaterialTheme.typography.bodySmall)

        if (ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        ui.message?.let { Text(it, color = MaterialTheme.colorScheme.secondary) }

        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onReceive, enabled = ui.ready, modifier = Modifier.weight(1f)) { Text("Receive") }
            Button(onClick = onPay, enabled = ui.ready, modifier = Modifier.weight(1f)) { Text("Pay") }
        }

        Spacer(Modifier.height(8.dp))
        Text("Online", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = loadText,
                onValueChange = { loadText = it },
                label = { Text("Amount") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = { parseMoney(loadText)?.let { vm.load(it); loadText = "" } },
                enabled = !ui.busy && parseMoney(loadText) != null,
            ) { Text("Load") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = vm::sync, enabled = !ui.busy) { Text("Sync") }
            OutlinedButton(onClick = vm::refresh, enabled = !ui.busy) { Text("Refresh bonds") }
        }

        Text("No internet?", style = MaterialTheme.typography.titleSmall)
        OutlinedButton(onClick = { askBluetooth.launch(BLUETOOTH_PERMISSIONS) }, enabled = !ui.busy && ui.pendingSync > 0) { Text("Send via nearby relay") }
    }
}

@Composable
fun ReceiveScreen(vm: WalletViewModel, onDone: () -> Unit) {
    var amountText by remember { mutableStateOf("") }
    var request by remember { mutableStateOf<PaymentRequest?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(0f) }
    val assembler = remember { Chunks.Assembler() }
    var done by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onDone) { Text("Back") }
        val req = request
        if (req == null) {
            Text("How much?", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = amountText,
                onValueChange = { amountText = it },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
            )
            Button(onClick = { request = parseMoney(amountText)?.let(vm::request) }, enabled = parseMoney(amountText) != null) {
                Text("Show code")
            }
            return@Column
        }

        Text("Ask the payer to scan this, then scan their code below", style = MaterialTheme.typography.bodyMedium)
        val qr = remember(req) { QrCodes.render(req.toQrText(), 600).asImageBitmap() }
        Image(qr, contentDescription = "Payment request", modifier = Modifier.fillMaxWidth(0.6f).aspectRatio(1f))

        if (!done) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            QrScanner(Modifier.fillMaxWidth().height(260.dp)) { text ->
                if (done || !QrFrames.isFrame(text)) return@QrScanner
                runCatching { assembler.add(QrFrames.decode(text)) }
                progress = assembler.received.toFloat() / assembler.total.coerceAtLeast(1)
                if (assembler.isComplete) {
                    done = true
                    scope.launch {
                        status = runCatching { vm.receive(assembler.payload()) }
                            .fold({ "Received ${formatMoney(it, req.currency)}" }, { "Payment rejected: ${it.message}" })
                    }
                }
            }
        }
        status?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
    }
}

@Composable
fun PayScreen(vm: WalletViewModel, onDone: () -> Unit) {
    var payment by remember { mutableStateOf<OutgoingPayment?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var scanned by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onDone) { Text("Back") }

        val p = payment
        if (p != null) {
            Text("Paid ${formatMoney(p.amount, vm.ui.value.currency)}. Hold this up until their phone confirms.")
            AnimatedQr(p.frames)
            return@Column
        }

        val req = scanned?.let { runCatching { PaymentRequest.fromQrText(it) }.getOrNull() }
        if (req == null) {
            Text("Scan the receiver's code", style = MaterialTheme.typography.titleMedium)
            QrScanner(Modifier.fillMaxWidth().height(360.dp)) { text ->
                if (text.startsWith(PaymentRequest.PREFIX)) scanned = text
            }
            TextButton(onClick = {
                scope.launch { payment = vm.lastPayment() ?: run { error = "No previous payment"; null } }
            }) { Text("Show my last payment again") }
        } else {
            Text("Pay ${formatMoney(req.amount, req.currency)}?", style = MaterialTheme.typography.headlineSmall)
            Text("To ${req.recipient.toHex().take(12)}…", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = {
                    scope.launch {
                        runCatching { vm.pay(scanned!!) }
                            .onSuccess { payment = it }
                            .onFailure { error = it.message }
                    }
                }) { Text("Pay") }
                OutlinedButton(onClick = { scanned = null; error = null }) { Text("Cancel") }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

/** Cycles through the frames; the receiver picks them up in whatever order it catches them. */
@Composable
private fun AnimatedQr(frames: List<String>) {
    val bitmaps = remember(frames) { frames.map { QrCodes.render(it, 800).asImageBitmap() } }
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(bitmaps) {
        while (true) {
            delay(FRAME_MS)
            index = (index + 1) % bitmaps.size
        }
    }
    Image(bitmaps[index], contentDescription = "Payment", modifier = Modifier.fillMaxWidth().aspectRatio(1f))
    Text("Frame ${index + 1} of ${bitmaps.size}", style = MaterialTheme.typography.bodySmall)
}

private const val FRAME_MS = 180L

private val BLUETOOTH_PERMISSIONS =
    if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
