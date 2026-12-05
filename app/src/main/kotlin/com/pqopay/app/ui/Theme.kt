package com.pqopay.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

object Ink {
    val paper = Color(0xFFF3F0E8)
    val paperDeep = Color(0xFFE8E3D7)
    val ink = Color(0xFF15171A)
    val inkSoft = Color(0xFF5E5D58)
    val rule = Color(0xFFD5CFC1)
    val green = Color(0xFF0E5B43)
    val greenSoft = Color(0xFFDCE8E1)
    val rust = Color(0xFFA8431B)
}

private val colors = lightColorScheme(
    primary = Ink.green,
    onPrimary = Ink.paper,
    secondary = Ink.ink,
    onSecondary = Ink.paper,
    background = Ink.paper,
    onBackground = Ink.ink,
    surface = Ink.paper,
    onSurface = Ink.ink,
    surfaceVariant = Ink.paperDeep,
    onSurfaceVariant = Ink.inkSoft,
    surfaceContainerLow = Ink.paper,
    surfaceContainer = Ink.paperDeep,
    surfaceContainerHigh = Ink.paperDeep,
    outline = Ink.rule,
    outlineVariant = Ink.rule,
    error = Ink.rust,
)

/** Tabular figures so amounts don't jiggle as digits change. */
private const val TNUM = "tnum"

private val type = Typography(
    displayLarge = TextStyle(fontSize = 56.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.03).em, fontFeatureSettings = TNUM),
    displayMedium = TextStyle(fontSize = 44.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.03).em, fontFeatureSettings = TNUM),
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.01).em),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = TNUM),
    labelLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.01.em),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.08.em),
    labelSmall = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace, letterSpacing = 0.02.em),
)

@Composable
fun PqoTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = colors, typography = type, content = content)
