package com.pqopay.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.pqopay.app.ui.BackBar
import com.pqopay.app.ui.Eyebrow
import com.pqopay.app.ui.Ink
import com.pqopay.app.ui.Keypad
import com.pqopay.app.ui.Rule
import com.pqopay.app.ui.Slab
import com.pqopay.app.ui.Wordmark
import kotlinx.coroutines.delay

private sealed interface SignUpStep {
    data object Details : SignUpStep
    data object ChoosePin : SignUpStep
    data class ConfirmPin(val pin: String) : SignUpStep
}

@Composable
fun SignUpScreen(auth: SampleAuth, onDone: () -> Unit) {
    var step by remember { mutableStateOf<SignUpStep>(SignUpStep.Details) }
    var name by rememberSaveable { mutableStateOf("") }
    var phone by rememberSaveable { mutableStateOf("") }

    when (val s = step) {
        SignUpStep.Details -> Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
            Column(Modifier.weight(1f).padding(horizontal = 24.dp)) {
                Spacer(Modifier.height(56.dp))
                Wordmark()
                Spacer(Modifier.height(28.dp))
                Text("Money that works\nwithout a signal.", style = MaterialTheme.typography.displayMedium.copy(fontFeatureSettings = null))
                Spacer(Modifier.height(14.dp))
                Text(
                    "Set up this phone. Your details stay on the device.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = Ink.inkSoft,
                )
                Spacer(Modifier.height(40.dp))
                Field("Your name", name, { name = it.take(40) }, KeyboardType.Text, KeyboardCapitalization.Words)
                Spacer(Modifier.height(24.dp))
                Field(
                    "Mobile number",
                    phone,
                    { phone = it.filter(Char::isDigit).take(10) },
                    KeyboardType.Phone,
                    prefix = "+977",
                    error = if (phone.length == 10 && !SampleAuth.isValidPhone(phone)) "Use a 98 or 97 number" else null,
                )
            }
            Slab(
                "Continue",
                { step = SignUpStep.ChoosePin },
                Modifier.fillMaxWidth().padding(24.dp),
                enabled = name.isNotBlank() && SampleAuth.isValidPhone(phone),
            )
        }

        SignUpStep.ChoosePin -> PinPad(
            title = "Choose a PIN",
            subtitle = "4 digits. You'll enter it each time you open the app.",
            onBack = { step = SignUpStep.Details },
        ) { pin ->
            step = SignUpStep.ConfirmPin(pin)
            null
        }

        is SignUpStep.ConfirmPin -> PinPad(
            title = "Enter it again",
            subtitle = "Just to be sure.",
            onBack = { step = SignUpStep.ChoosePin },
        ) { pin ->
            if (pin == s.pin) {
                auth.create(name, phone, pin)
                onDone()
                null
            } else {
                "Those didn't match. Try again."
            }
        }
    }
}

@Composable
fun UnlockScreen(auth: SampleAuth, onUnlocked: () -> Unit) {
    val first = auth.name.substringBefore(' ').ifBlank { "there" }
    PinPad(
        showMark = true,
        title = "Namaste, $first",
        subtitle = "Enter your PIN · ${maskPhone(auth.phone)}",
        onBack = null,
    ) { pin ->
        when (val r = auth.check(pin)) {
            SampleAuth.Result.Ok -> {
                onUnlocked()
                null
            }
            is SampleAuth.Result.Wrong -> "Wrong PIN. ${r.attemptsLeft} ${if (r.attemptsLeft == 1) "try" else "tries"} left."
            is SampleAuth.Result.LockedOut -> "Too many tries. Wait ${r.seconds} seconds."
        }
    }
}

/**
 * Four dots and a keypad. [onComplete] gets the PIN once four digits are in and returns
 * an error to show (the dots clear), or null if the screen is moving on.
 */
@Composable
private fun PinPad(
    showMark: Boolean = false,
    title: String,
    subtitle: String,
    onBack: (() -> Unit)?,
    onComplete: (pin: String) -> String?,
) {
    var pin by remember(title) { mutableStateOf("") }
    var error by remember(title) { mutableStateOf<String?>(null) }

    LaunchedEffect(pin) {
        if (pin.length == SampleAuth.PIN_LENGTH) {
            delay(120) // let the last dot fill before moving on
            val e = onComplete(pin)
            if (e != null) {
                error = e
                pin = ""
            }
        }
    }

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        if (onBack != null) BackBar("", onBack) else Spacer(Modifier.height(60.dp))
        Column(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            if (showMark) {
                Image(painterResource(R.drawable.ic_pqopay_mark), contentDescription = "pqopay", modifier = Modifier.height(44.dp))
                Spacer(Modifier.height(28.dp))
            }
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Ink.inkSoft)
            Spacer(Modifier.height(32.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                repeat(SampleAuth.PIN_LENGTH) { i ->
                    val filled = i < pin.length
                    Box(
                        Modifier
                            .size(14.dp)
                            .then(if (filled) Modifier.background(Ink.ink, CircleShape) else Modifier.border(1.5.dp, Ink.inkSoft, CircleShape)),
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            Text(error ?: " ", style = MaterialTheme.typography.bodyMedium, color = Ink.rust)
            Spacer(Modifier.weight(1f))
        }
        Keypad(
            onKey = { k ->
                error = null
                pin = when {
                    k == '<' -> pin.dropLast(1)
                    pin.length < SampleAuth.PIN_LENGTH -> pin + k
                    else -> pin
                }
            },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            decimal = false,
        )
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    keyboard: KeyboardType,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    prefix: String? = null,
    error: String? = null,
) {
    Eyebrow(label)
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (prefix != null) {
            Text(prefix, style = MaterialTheme.typography.bodyLarge, color = Ink.inkSoft)
            Spacer(Modifier.width(10.dp))
        }
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink.ink),
            cursorBrush = SolidColor(Ink.green),
            keyboardOptions = KeyboardOptions(keyboardType = keyboard, capitalization = capitalization, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        )
    }
    Rule()
    if (error != null) {
        Spacer(Modifier.height(6.dp))
        Text(error, style = MaterialTheme.typography.bodyMedium, color = Ink.rust)
    }
}

private fun maskPhone(phone: String) = if (phone.length == 10) "${phone.take(3)}•••••${phone.takeLast(2)}" else phone
