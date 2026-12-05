package com.quantapay.core

import com.quantapay.core.crypto.MlDsa
import com.quantapay.core.crypto.Sha3
import com.quantapay.core.crypto.SigningKey
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * A fixed-value note minted by the issuer against real money that was loaded into an
 * account. It names its first owner by key hash; after that it moves through [Hop]s.
 */
class Bond(
    val id: Bytes,
    val amount: Long,
    val currency: String,
    val issuedAt: Long,
    val expiresAt: Long,
    val owner: Bytes,
    val issuerSignature: ByteArray,
) {
    init {
        require(id.size == ID_SIZE) { "bond id must be $ID_SIZE bytes" }
        require(owner.size == 32) { "owner must be a 32 byte key hash" }
        require(amount > 0) { "amount must be positive" }
        require(currency.length == 3) { "currency must be an ISO 4217 code" }
    }

    fun isExpired(nowSeconds: Long) = nowSeconds >= expiresAt

    fun verifyIssuer(issuerPublicKey: ByteArray) =
        MlDsa.verify(issuerPublicKey, signedBody(id, amount, currency, issuedAt, expiresAt, owner), issuerSignature)

    fun encode(): ByteArray = ByteWriter(64 + MlDsa.SIGNATURE_SIZE)
        .raw(body())
        .raw(issuerSignature)
        .toByteArray()

    /** Hash that the first hop links back to. */
    fun digest(): Bytes = Sha3.hash(encode())

    private fun body() = signedBody(id, amount, currency, issuedAt, expiresAt, owner)

    companion object {
        const val VERSION = 1
        const val ID_SIZE = 16
        val LIFETIME_SECONDS = TimeUnit.DAYS.toSeconds(30)

        private val TAG = "QPAY-BOND-1".toByteArray()
        private val random = SecureRandom()

        fun mint(
            issuer: SigningKey,
            owner: Bytes,
            amount: Long,
            currency: String,
            nowSeconds: Long,
        ): Bond {
            val id = Bytes(ByteArray(ID_SIZE).also(random::nextBytes))
            val expires = nowSeconds + LIFETIME_SECONDS
            val sig = issuer.sign(signedBody(id, amount, currency, nowSeconds, expires, owner))
            return Bond(id, amount, currency, nowSeconds, expires, owner, sig)
        }

        fun read(r: ByteReader): Bond {
            val version = r.u8()
            if (version != VERSION) throw MalformedDataException("unknown bond version $version")
            r.raw(TAG.size).also {
                if (!it.contentEquals(TAG)) throw MalformedDataException("not a bond")
            }
            return Bond(
                id = r.bytes(ID_SIZE),
                amount = r.i64(),
                currency = r.ascii(3),
                issuedAt = r.i64(),
                expiresAt = r.i64(),
                owner = r.bytes(32),
                issuerSignature = r.raw(MlDsa.SIGNATURE_SIZE),
            )
        }

        private fun signedBody(
            id: Bytes, amount: Long, currency: String, issuedAt: Long, expiresAt: Long, owner: Bytes,
        ) = ByteWriter()
            .u8(VERSION)
            .raw(TAG)
            .raw(id)
            .i64(amount)
            .ascii(currency, 3)
            .i64(issuedAt)
            .i64(expiresAt)
            .raw(owner)
            .toByteArray()
    }
}
