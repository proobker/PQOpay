package com.quantapay.server

/**
 * Where real money comes in. Only money that a gateway confirms is ever minted into bonds.
 */
interface PaymentGateway {
    /** Returns a reference for the captured payment, or throws if it didn't go through. */
    fun capture(paymentToken: String, amount: Long, currency: String): String
}

class PaymentFailedException(message: String) : Exception(message)

/**
 * Accepts tokens of the form "dev_<anything>" so the app can be exercised without a
 * card processor. Never enable this in production (see QP_DEV_PAYMENTS in Main.kt).
 */
class DevPaymentGateway : PaymentGateway {
    private val used = HashSet<String>()

    @Synchronized
    override fun capture(paymentToken: String, amount: Long, currency: String): String {
        if (!paymentToken.startsWith("dev_")) throw PaymentFailedException("unrecognised payment token")
        if (!used.add(paymentToken)) throw PaymentFailedException("payment token already used")
        return "dev-${used.size}"
    }
}
