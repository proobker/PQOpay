package com.quantapay.core

import java.util.Base64

/** What the receiving phone shows first: who to pay and how much. */
class PaymentRequest(val recipient: Bytes, val amount: Long, val currency: String) {
    init {
        require(recipient.size == 32)
        require(amount > 0)
        require(currency.length == 3)
    }

    fun toQrText(): String {
        val body = ByteWriter().u8(VERSION).raw(recipient).i64(amount).ascii(currency, 3).toByteArray()
        return PREFIX + b64.encodeToString(body)
    }

    companion object {
        private const val VERSION = 1
        const val PREFIX = "QPR1:"
        private val b64 = Base64.getUrlEncoder().withoutPadding()

        fun fromQrText(text: String): PaymentRequest {
            if (!text.startsWith(PREFIX)) throw MalformedDataException("not a payment request")
            val r = ByteReader(Base64.getUrlDecoder().decode(text.substring(PREFIX.length)))
            if (r.u8() != VERSION) throw MalformedDataException("unknown request version")
            return PaymentRequest(r.bytes(32), r.i64(), r.ascii(3)).also { r.expectEnd() }
        }
    }
}

/** The bonds a payer hands over in answer to a [PaymentRequest]. */
class Payment(val chains: List<BondChain>) {
    val amount: Long get() = chains.sumOf { it.amount }

    fun encode(): ByteArray {
        val w = ByteWriter().u8(VERSION).u8(chains.size)
        chains.forEach { w.blob(it.encode()) }
        return w.toByteArray()
    }

    /**
     * Checks every bond is valid and now belongs to [recipient]. Does not (cannot) rule out
     * a double spend; the wallet checks its own history and the server checks the rest.
     */
    fun verifyFor(recipient: Bytes, issuerPublicKey: ByteArray, nowSeconds: Long) {
        if (chains.isEmpty()) throw InvalidBondException("empty payment")
        if (chains.map { it.id }.toSet().size != chains.size) throw InvalidBondException("duplicate bond in payment")
        for (c in chains) {
            c.verify(issuerPublicKey, nowSeconds)
            if (c.owner != recipient) throw InvalidBondException("bond ${c.id} is not addressed to us")
        }
    }

    companion object {
        private const val VERSION = 1

        fun decode(bytes: ByteArray): Payment {
            val r = ByteReader(bytes)
            if (r.u8() != VERSION) throw MalformedDataException("unknown payment version")
            val n = r.u8()
            return Payment(List(n) { BondChain.decode(r.blob()) }).also { r.expectEnd() }
        }
    }
}
