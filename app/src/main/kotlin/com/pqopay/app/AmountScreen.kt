package com.pqopay.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pqopay.app.ui.BackBar
import com.pqopay.app.ui.Entry
import com.pqopay.app.ui.Ink
import com.pqopay.app.ui.Keypad
import com.pqopay.app.ui.Slab
import com.pqopay.app.ui.currencyLabel

/** Amount entry shared by "add money" and "receive". */
@Composable
fun AmountScreen(
    title: String,
    hint: String,
    action: String,
    currency: String,
    onBack: () -> Unit,
    onDone: (Long) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val entry = Entry(text)

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        BackBar(title, onBack)
        Column(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            Text(currencyLabel(currency), style = MaterialTheme.typography.labelMedium, color = Ink.inkSoft)
            Text(
                entry.display(),
                style = MaterialTheme.typography.displayLarge,
                color = if (entry.minor > 0) Ink.ink else Ink.inkSoft.copy(alpha = 0.5f),
            )
            Spacer(Modifier.height(8.dp))
            Text(hint, style = MaterialTheme.typography.bodyMedium, color = Ink.inkSoft)
            Spacer(Modifier.weight(1f))
        }
        Keypad({ text = entry.press(it).text }, Modifier.padding(horizontal = 16.dp))
        Slab(
            action,
            { onDone(entry.minor) },
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
            enabled = entry.minor > 0,
        )
    }
}
