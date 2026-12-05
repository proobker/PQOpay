package com.pqopay.core

import java.util.Base64

object Chunks {
    const val MAGIC = 0x51
    const val HEADER_SIZE = 9
    const val MAX_FRAMES = 0xffff

    fun split(payload: ByteArray, maxFrameSize: Int, transferId: Long): List<ByteArray> {
        val maxData = maxFrameSize - HEADER_SIZE
        require(maxData > 0) { "frame size too small" }
        val total = maxOf(1, (payload.size + maxData - 1) / maxData)
        require(total <= MAX_FRAMES) { "payload too large" }
        val dataSize = maxOf(1, (payload.size + total - 1) / total)
        return List(total) { i ->
            val from = i * dataSize
            val to = minOf(payload.size, from + dataSize)
            ByteWriter(HEADER_SIZE + to - from)
                .u8(MAGIC)
                .u32(transferId and 0xffffffffL)
                .u16(i)
                .u16(total)
                .raw(payload.copyOfRange(from, to))
                .toByteArray()
        }
    }

    class Frame(val transferId: Long, val index: Int, val total: Int, val data: ByteArray)

    fun parse(frame: ByteArray): Frame {
        val r = ByteReader(frame)
        if (r.u8() != MAGIC) throw MalformedDataException("bad frame magic")
        val id = r.u32()
        val index = r.u16()
        val total = r.u16()
        if (total == 0 || index >= total) throw MalformedDataException("bad frame index $index/$total")
        return Frame(id, index, total, r.raw(r.remaining))
    }

    class Assembler {
        private var transferId = -1L
        private var parts: Array<ByteArray?> = emptyArray()

        var received = 0
            private set
        val total: Int get() = parts.size
        val isComplete: Boolean get() = total > 0 && received == total

        fun add(frame: ByteArray): Boolean {
            val f = parse(frame)
            if (f.transferId != transferId || f.total != parts.size) {
                transferId = f.transferId
                parts = arrayOfNulls(f.total)
                received = 0
            }
            if (parts[f.index] != null) return false
            parts[f.index] = f.data
            received++
            return true
        }

        fun payload(): ByteArray {
            check(isComplete) { "missing ${total - received} frames" }
            val w = ByteWriter(parts.sumOf { it!!.size })
            parts.forEach { w.raw(it!!) }
            return w.toByteArray()
        }
    }
}

object QrFrames {
    const val PREFIX = "PQF1:"

    const val DEFAULT_FRAME_BYTES = 700

    private val enc = Base64.getUrlEncoder().withoutPadding()
    private val dec = Base64.getUrlDecoder()

    fun encode(payload: ByteArray, transferId: Long, frameBytes: Int = DEFAULT_FRAME_BYTES): List<String> =
        Chunks.split(payload, frameBytes, transferId).map { PREFIX + enc.encodeToString(it) }

    fun isFrame(text: String) = text.startsWith(PREFIX)

    fun decode(text: String): ByteArray {
        if (!isFrame(text)) throw MalformedDataException("not a payment frame")
        return dec.decode(text.substring(PREFIX.length))
    }
}
