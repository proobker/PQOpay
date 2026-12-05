package com.pqopay.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pqopay.app.R

/** Currency small at the top left, then whole units, then paisa/cents in a lighter tone. */
@Composable
fun Amount(minor: Long, currency: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = Ink.ink) {
    val whole = groupWhole(minor / 100, currency)
    val cents = "%02d".format(minor % 100)
    Row(modifier) {
        Text(
            currencyLabel(currency),
            fontSize = style.fontSize * 0.34f,
            fontWeight = FontWeight.Medium,
            color = Ink.inkSoft,
            modifier = Modifier.padding(top = (style.fontSize.value * 0.22f).dp, end = 6.dp),
        )
        Text(
            buildAnnotatedString {
                append(whole)
                withStyle(SpanStyle(color = color.copy(alpha = 0.4f))) { append(".$cents") }
            },
            style = style,
            color = color,
        )
    }
}

/** Small spaced caps label used for section headings. */
@Composable
fun Eyebrow(text: String, modifier: Modifier = Modifier, color: Color = Ink.inkSoft) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelMedium, color = color, modifier = modifier)
}

@Composable
fun Rule(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(Ink.rule))
}

/** Full-width flat button. Primary is filled ink; secondary is outlined. */
@Composable
fun Slab(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
    fill: Color = Ink.ink,
) {
    val shape = RoundedCornerShape(14.dp)
    val bg = when {
        !enabled -> Ink.paperDeep
        primary -> fill
        else -> Color.Transparent
    }
    val fg = when {
        !enabled -> Ink.inkSoft.copy(alpha = 0.6f)
        primary -> Ink.paper
        else -> Ink.ink
    }
    Box(
        modifier
            .height(58.dp)
            .clip(shape)
            .background(bg)
            .then(if (!primary && enabled) Modifier.border(1.dp, Ink.ink, shape) else Modifier)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = fg)
    }
}

@Composable
fun TextLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Ink.green) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = color,
        modifier = modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
    )
}

/** Top bar with a back arrow drawn as text, and an optional title. */
@Composable
fun BackBar(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 24.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Text("←", fontSize = 22.sp, color = Ink.ink)
        }
        Spacer(Modifier.width(4.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
}

/** A thin determinate bar: track in rule colour, fill in green. */
@Composable
fun Progress(fraction: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Ink.rule)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(4.dp).background(Ink.green))
    }
}

@Composable
fun Note(text: String, modifier: Modifier = Modifier, warn: Boolean = false) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (warn) Ink.rust.copy(alpha = 0.08f) else Ink.greenSoft)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(if (warn) Ink.rust else Ink.green))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Ink.ink)
    }
}

/** "3fd6ef43c75c..." -> "3fd6 ef43 c75c" */
fun shortId(hex: String) = hex.take(12).chunked(4).joinToString(" ")

/** The pqopay mark and name, the mark about 1.2× the height of the text as in the logo kit. */
@Composable
fun Wordmark(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.ic_pqopay_mark), contentDescription = null, modifier = Modifier.height(20.dp))
        Spacer(Modifier.width(8.dp))
        Text("pqopay", style = MaterialTheme.typography.titleMedium.copy(letterSpacing = (-0.2).sp))
    }
}
