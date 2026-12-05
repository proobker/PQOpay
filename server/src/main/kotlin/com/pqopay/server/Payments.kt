package com.pqopay.server

interface PaymentGateway {
    fun capture(paymentToken: String, amount: Long, currency: String): String
}

open class PaymentFailedException(message: String) : Exception(message)

// Accepts any dev_ token as paid. Never enable in production.
class DevPaymentGateway : PaymentGateway {
    override fun capture(paymentToken: String, amount: Long, currency: String): String {
        if (!paymentToken.startsWith("dev_")) throw PaymentFailedException("unrecognised payment token")
        return paymentToken
    }
}
