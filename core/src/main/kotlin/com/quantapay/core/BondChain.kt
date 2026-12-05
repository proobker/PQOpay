package com.quantapay.core

import com.quantapay.core.crypto.MlDsa
import com.quantapay.core.crypto.Sha3
import com.quantapay.core.crypto.SigningKey

/**
 * One offline handover. The current owner reveals their public key (which must hash to
 * the owner named by the previous link) and signs the new owner's key hash.
 */
class Hop(
    val index: Int,
    val fromKey: ByteArray,
    val to: Bytes,
    val at: Long,
    val signature: ByteArray,
) {
    val from: Bytes get() = Sha3.hash(fromKey)

    fun encode(): ByteArray = ByteWriter(MlDsa.PUBLIC_KEY_SIZE + MlDsa.SIGNATURE_SIZE + 48)
        .u8(index)
        .raw(fromKey)
        .raw(to)
        .i64(at)
        .raw(signature)
        .toByteArray()

    internal companion object {
        private val TAG = "QPAY-HOP-1".toByteArray()

        fun signedBody(bondId: Bytes, index: Int, to: Bytes, at: Long, previous: Bytes) = ByteWriter()
            .raw(TAG)
            .raw(bondId)
            .u8(index)
            .raw(to)
            .i64(at)
            .raw(previous)
            .toByteArray()

        fun read(r: ByteReader) = Hop(
            index = r.u8(),
            fromKey = r.raw(MlDsa.PUBLIC_KEY_SIZE),
            to = r.bytes(32),
            at = r.i64(),
            signature = r.raw(MlDsa.SIGNATURE_SIZE),
        )
    }
}

class InvalidBondException(message: String) : Exception(message)

/**
 * A bond together with every handover since it was minted. This is the thing that
 * actually moves between phones.
 *
 * Offline we can prove a chain is well formed, but not that the sender hasn't signed the
 * same bond over to someone else as well. That is caught when either copy reaches the
 * server (see the server's Ledger), and the hop cap below bounds how far a forked bond
 * can travel before someone has to go online.
 */
class BondChain(val bond: Bond, val hops: List<Hop> = emptyList()) {

    val id: Bytes get() = bond.id
    val amount: Long get() = bond.amount
    val owner: Bytes get() = hops.lastOrNull()?.to ?: bond.owner

    fun encode(): ByteArray {
        val w = ByteWriter(bond.encode().size + hops.size * 3800)
            .raw(bond.encode())
            .u8(hops.size)
        hops.forEach { w.raw(it.encode()) }
        return w.toByteArray()
    }

    /**
     * Throws [InvalidBondException] unless the chain is issued by [issuerPublicKey],
     * correctly linked and signed, unexpired at [nowSeconds], and within the hop limit.
     */
    fun verify(issuerPublicKey: ByteArray, nowSeconds: Long) {
        verifyStructure(issuerPublicKey)
        if (bond.isExpired(nowSeconds)) fail("bond expired")
    }

    /**
     * Same as [verify] but ignores expiry of the bond itself; the server uses this so an
     * expired bond can still be redeemed, as long as every handover happened in time.
     */
    fun verifyStructure(issuerPublicKey: ByteArray) {
        if (!bond.verifyIssuer(issuerPublicKey)) fail("issuer signature does not verify")
        if (hops.size > MAX_HOPS) fail("too many hops (${hops.size})")

        var expectedOwner = bond.owner
        var previous = bond.digest()
        hops.forEachIndexed { i, hop ->
            if (hop.index != i) fail("hop $i has index ${hop.index}")
            if (hop.from != expectedOwner) fail("hop $i is not signed by the owner")
            if (hop.at > bond.expiresAt) fail("hop $i happened after expiry")
            if (hop.at < bond.issuedAt) fail("hop $i predates the bond")
            val body = Hop.signedBody(bond.id, i, hop.to, hop.at, previous)
            if (!MlDsa.verify(hop.fromKey, body, hop.signature)) fail("hop $i signature does not verify")
            expectedOwner = hop.to
            previous = Sha3.hash(hop.encode())
        }
    }

    fun transferTo(ownerKey: SigningKey, recipient: Bytes, nowSeconds: Long): BondChain {
        if (ownerKey.id != owner) throw InvalidBondException("this key does not own the bond")
        if (hops.size >= MAX_HOPS) throw InvalidBondException("bond must be refreshed online before it can move again")
        if (bond.isExpired(nowSeconds)) throw InvalidBondException("bond expired")

        val index = hops.size
        val previous = hops.lastOrNull()?.let { Sha3.hash(it.encode()) } ?: bond.digest()
        val sig = ownerKey.sign(Hop.signedBody(bond.id, index, recipient, nowSeconds, previous))
        return BondChain(bond, hops + Hop(index, ownerKey.publicKey, recipient, nowSeconds, sig))
    }

    /** True if [other] is this chain plus zero or more further hops. */
    fun isPrefixOf(other: BondChain): Boolean {
        if (other.bond.id != bond.id || other.hops.size < hops.size) return false
        return hops.indices.all { hops[it].encode().contentEquals(other.hops[it].encode()) }
    }

    /** Index of the first hop where the two chains disagree, or null if one extends the other. */
    fun forkPoint(other: BondChain): Int? {
        require(other.bond.id == bond.id) { "different bonds" }
        val shared = minOf(hops.size, other.hops.size)
        for (i in 0 until shared) {
            if (!hops[i].encode().contentEquals(other.hops[i].encode())) return i
        }
        return null
    }

    private fun fail(reason: String): Nothing = throw InvalidBondException(reason)

    companion object {
        /**
         * Each hop adds ~3.7 KB (public key + signature), so this mostly keeps payments
         * scannable. It also limits how far a double-spent bond can get offline.
         */
        const val MAX_HOPS = 4

        fun decode(bytes: ByteArray): BondChain {
            val r = ByteReader(bytes)
            return read(r).also { r.expectEnd() }
        }

        fun read(r: ByteReader): BondChain {
            val bond = Bond.read(r)
            val count = r.u8()
            if (count > MAX_HOPS) throw MalformedDataException("too many hops")
            return BondChain(bond, List(count) { Hop.read(r) })
        }
    }
}
