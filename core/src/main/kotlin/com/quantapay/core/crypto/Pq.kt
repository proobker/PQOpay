package com.quantapay.core.crypto

import com.quantapay.core.Bytes
import org.bouncycastle.crypto.digests.SHA3Digest
import org.bouncycastle.crypto.params.ParametersWithRandom
import org.bouncycastle.pqc.crypto.mldsa.MLDSAKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAKeyPairGenerator
import org.bouncycastle.pqc.crypto.mldsa.MLDSAParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAPublicKeyParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSASigner
import java.security.SecureRandom

/**
 * ML-DSA-44 (FIPS 204). We use the smallest parameter set everywhere because every
 * signature ends up inside a QR code; 44 is NIST category 2, which is still beyond
 * reach of known quantum attacks.
 *
 * Uses the BouncyCastle lightweight API directly rather than the JCA provider, which
 * avoids fighting with the stripped-down BC provider Android ships.
 */
object MlDsa {
    const val PUBLIC_KEY_SIZE = 1312
    const val SEED_SIZE = 32
    const val SIGNATURE_SIZE = 2420

    internal val params: MLDSAParameters = MLDSAParameters.ml_dsa_44
    internal val random = SecureRandom()

    fun generate(rng: SecureRandom = random): SigningKey {
        val gen = MLDSAKeyPairGenerator()
        gen.init(MLDSAKeyGenerationParameters(rng, params))
        val priv = gen.generateKeyPair().private as MLDSAPrivateKeyParameters
        return SigningKey(priv.seed)
    }

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != PUBLIC_KEY_SIZE || signature.size != SIGNATURE_SIZE) return false
        val signer = MLDSASigner()
        signer.init(false, MLDSAPublicKeyParameters(params, publicKey))
        signer.update(message, 0, message.size)
        return signer.verifySignature(signature)
    }
}

/**
 * Keys are stored as the 32-byte FIPS 204 seed and expanded on load. Besides being small,
 * this sidesteps a BouncyCastle 1.79 bug where a key rebuilt from its full 2560-byte
 * encoding produces signatures that don't verify.
 */
class SigningKey(seed: ByteArray) {
    private val seed = seed.copyOf()
    private val priv = MLDSAPrivateKeyParameters(MlDsa.params, this.seed)

    init {
        require(seed.size == MlDsa.SEED_SIZE) { "expected a ${MlDsa.SEED_SIZE} byte seed" }
    }

    val publicKey: ByteArray get() = priv.publicKey

    /** Accounts and bond owners are identified by the hash of their public key. */
    val id: Bytes by lazy { Sha3.hash(priv.publicKey) }

    fun sign(message: ByteArray): ByteArray {
        val signer = MLDSASigner()
        signer.init(true, ParametersWithRandom(priv, MlDsa.random))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun seedBytes(): ByteArray = seed.copyOf()
}

object Sha3 {
    fun digest(vararg parts: ByteArray): ByteArray {
        val d = SHA3Digest(256)
        for (p in parts) d.update(p, 0, p.size)
        return ByteArray(32).also { d.doFinal(it, 0) }
    }

    fun hash(vararg parts: ByteArray) = Bytes(digest(*parts))
}
