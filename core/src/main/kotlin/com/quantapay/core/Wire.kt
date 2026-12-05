package com.quantapay.core

import java.io.ByteArrayOutputStream

class MalformedDataException(message: String) : Exception(message)

/** Big-endian writer for the binary formats. Everything on the wire goes through here. */
class ByteWriter(initialSize: Int = 256) {
    private val out = ByteArrayOutputStream(initialSize)

    fun u8(v: Int) = apply { out.write(v) }

    fun u16(v: Int) = apply {
        require(v in 0..0xffff) { "u16 out of range: $v" }
        out.write(v ushr 8)
        out.write(v)
    }

    fun u32(v: Long) = apply {
        require(v in 0..0xffffffffL) { "u32 out of range: $v" }
        for (shift in 24 downTo 0 step 8) out.write((v ushr shift).toInt())
    }

    fun i64(v: Long) = apply {
        for (shift in 56 downTo 0 step 8) out.write((v ushr shift).toInt())
    }

    fun raw(b: ByteArray) = apply { out.write(b) }

    fun raw(b: Bytes) = raw(b.toByteArray())

    /** Length-prefixed (u32) byte string. */
    fun blob(b: ByteArray) = apply {
        u32(b.size.toLong())
        out.write(b)
    }

    fun ascii(s: String, length: Int) = apply {
        val b = s.toByteArray(Charsets.US_ASCII)
        require(b.size == length) { "expected $length ascii chars, got '$s'" }
        out.write(b)
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

class ByteReader(private val buf: ByteArray) {
    private var pos = 0

    val remaining: Int get() = buf.size - pos

    private fun need(n: Int) {
        if (n < 0 || remaining < n) throw MalformedDataException("need $n bytes, have $remaining")
    }

    fun u8(): Int {
        need(1)
        return buf[pos++].toInt() and 0xff
    }

    fun u16(): Int = (u8() shl 8) or u8()

    fun u32(): Long {
        var v = 0L
        repeat(4) { v = (v shl 8) or u8().toLong() }
        return v
    }

    fun i64(): Long {
        var v = 0L
        repeat(8) { v = (v shl 8) or u8().toLong() }
        return v
    }

    fun raw(n: Int): ByteArray {
        need(n)
        return buf.copyOfRange(pos, pos + n).also { pos += n }
    }

    fun bytes(n: Int) = Bytes(raw(n))

    fun blob(maxSize: Int = MAX_BLOB): ByteArray {
        val len = u32()
        if (len > maxSize) throw MalformedDataException("blob of $len bytes exceeds $maxSize")
        return raw(len.toInt())
    }

    fun ascii(length: Int) = String(raw(length), Charsets.US_ASCII)

    fun expectEnd() {
        if (remaining != 0) throw MalformedDataException("$remaining trailing bytes")
    }

    companion object {
        const val MAX_BLOB = 4 * 1024 * 1024
    }
}
