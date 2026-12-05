package com.pqopay.app.ui

/** "Rs" for rupees; other currencies show their ISO code. */
fun currencyLabel(code: String) = when (code) {
    "NPR" -> "Rs"
    else -> code
}

/**
 * Whole units with separators. Rupee amounts use the lakh/crore grouping people in Nepal
 * read naturally (12,34,567); everything else uses groups of three.
 */
fun groupWhole(units: Long, code: String): String {
    if (code != "NPR") return "%,d".format(units)
    val s = units.toString()
    if (s.length <= 3) return s
    val head = s.dropLast(3)
    val tail = s.takeLast(3)
    val pairs = head.reversed().chunked(2).joinToString(",").reversed()
    return "$pairs,$tail"
}

fun formatMoney(minor: Long, code: String): String =
    "${currencyLabel(code)} ${groupWhole(minor / 100, code)}.${"%02d".format(minor % 100)}"
