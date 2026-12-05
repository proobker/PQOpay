package com.pqopay.core

import com.pqopay.core.crypto.MlDsa
import com.pqopay.core.crypto.Sha3
import com.pqopay.core.crypto.SigningKey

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
        private val TAG = "PQO-HOP-1".toByteArray()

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

    fun verify(issuerPublicKey: ByteArray, nowSeconds: Long) {
        verifyStructure(issuerPublicKey)
        if (bond.isExpired(nowSeconds)) fail("bond expired")
    }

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
        // Each hop adds ~3.7 KB to the QR, and this bounds how far a double-spent bond travels offline.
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
