package com.pqopay.server

/**
 * Where real money comes in. Only money that a gateway confirms is ever minted into bonds.
 */
interface PaymentGateway {
    /**
     * Returns a reference for the captured payment, or throws if it didn't go through. The
     * reference must be unique per real payment; the ledger refuses to mint twice for it.
     */
    fun capture(paymentToken: String, amount: Long, currency: String): String
}

open class PaymentFailedException(message: String) : Exception(message)

/**
 * Accepts tokens of the form "dev_<anything>" so the app can be exercised without a
 * card processor. Never enable this in production (see PQO_DEV_PAYMENTS in Main.kt).
 */
class DevPaymentGateway : PaymentGateway {
    // The token doubles as the payment reference, so the ledger's unique payment_ref is
    // what stops a token being used twice, across restarts too.
    override fun capture(paymentToken: String, amount: Long, currency: String): String {
        if (!paymentToken.startsWith("dev_")) throw PaymentFailedException("unrecognised payment token")
        return paymentToken
    }
}
