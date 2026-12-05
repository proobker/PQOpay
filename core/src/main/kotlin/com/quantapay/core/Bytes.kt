package com.quantapay.core

/**
 * Immutable byte string with value equality, so ids and key hashes can be used as map keys.
 */
class Bytes(bytes: ByteArray) {
    private val data = bytes.copyOf()

    val size: Int get() = data.size

    fun toByteArray(): ByteArray = data.copyOf()

    fun toHex(): String = data.toHex()

    override fun equals(other: Any?) = other is Bytes && data.contentEquals(other.data)

    override fun hashCode() = data.contentHashCode()

    override fun toString() = toHex()

    companion object {
        fun fromHex(hex: String) = Bytes(hex.hexToBytes())
    }
}

fun ByteArray.toHex(): String {
    val sb = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xff
        sb.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
    }
    return sb.toString()
}

fun String.hexToBytes(): ByteArray {
    require(length % 2 == 0) { "odd hex length" }
    return ByteArray(length / 2) { i ->
        ((Character.digit(this[i * 2], 16) shl 4) or Character.digit(this[i * 2 + 1], 16)).toByte()
    }
}

private const val HEX = "0123456789abcdef"
