package com.pqopay.app.ui

fun currencyLabel(code: String) = when (code) {
    "NPR" -> "Rs"
    else -> code
}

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
