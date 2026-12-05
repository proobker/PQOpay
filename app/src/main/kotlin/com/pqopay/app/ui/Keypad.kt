package com.pqopay.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Amount being typed, kept as text so "12." and "12.0" display the way they were typed.
 * Limited to seven whole digits and two decimals.
 */
@JvmInline
value class Entry(val text: String = "") {
    fun press(key: Char): Entry = when {
        key == '<' -> Entry(text.dropLast(1))
        key == '.' && ('.' in text) -> this
        key == '.' -> Entry(if (text.isEmpty()) "0." else "$text.")
        '.' in text && text.substringAfter('.').length >= 2 -> this
        '.' !in text && text.length >= 7 -> this
        text == "0" -> Entry(key.toString())
        else -> Entry(text + key)
    }

    /** Minor units, or 0 if nothing valid has been typed. */
    val minor: Long
        get() {
            if (text.isEmpty()) return 0
            val whole = text.substringBefore('.').ifEmpty { "0" }.toLong()
            val frac = text.substringAfter('.', "").padEnd(2, '0').take(2).toLong()
            return whole * 100 + frac
        }

    fun display(): String = if (text.isEmpty()) "0" else text
}

@Composable
fun Keypad(onKey: (Char) -> Unit, modifier: Modifier = Modifier, decimal: Boolean = true) {
    val rows = listOf("123", "456", "789", if (decimal) ".0<" else " 0<")
    Column(modifier.fillMaxWidth()) {
        for (row in rows) {
            Row(Modifier.fillMaxWidth()) {
                for (k in row) {
                    Box(
                        Modifier
                            .weight(1f)
                            .height(64.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = k != ' ') { onKey(k) },
                        contentAlignment = Alignment.Center,
                    ) {
                        when (k) {
                            '<' -> Backspace()
                            ' ' -> Unit
                            else -> Text(k.toString(), fontSize = 26.sp, fontWeight = FontWeight.Normal, color = Ink.ink)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Backspace() {
    Canvas(Modifier.size(width = 28.dp, height = 20.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val body = Path().apply {
            moveTo(w * 0.3f, 0f)
            lineTo(w, 0f)
            lineTo(w, h)
            lineTo(w * 0.3f, h)
            lineTo(0f, h / 2)
            close()
        }
        drawPath(body, Ink.ink, style = stroke)
        val cx = w * 0.64f
        val cy = h / 2
        val d = h * 0.2f
        drawLine(Ink.ink, Offset(cx - d, cy - d), Offset(cx + d, cy + d), stroke.width, StrokeCap.Round)
        drawLine(Ink.ink, Offset(cx - d, cy + d), Offset(cx + d, cy - d), stroke.width, StrokeCap.Round)
    }
}
