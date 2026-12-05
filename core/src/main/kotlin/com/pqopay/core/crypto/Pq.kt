package com.pqopay.core.crypto

import com.pqopay.core.Bytes
import org.bouncycastle.crypto.digests.SHA3Digest
import org.bouncycastle.crypto.params.ParametersWithRandom
import org.bouncycastle.pqc.crypto.mldsa.MLDSAKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAKeyPairGenerator
import org.bouncycastle.pqc.crypto.mldsa.MLDSAParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAPublicKeyParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSASigner
import java.security.SecureRandom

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

// Kept as the 32-byte seed: BouncyCastle 1.79 signs wrongly with a key rebuilt from its full encoding.
class SigningKey(seed: ByteArray) {
    private val seed = seed.copyOf()
    private val priv = MLDSAPrivateKeyParameters(MlDsa.params, this.seed)

    init {
        require(seed.size == MlDsa.SEED_SIZE) { "expected a ${MlDsa.SEED_SIZE} byte seed" }
    }

    val publicKey: ByteArray get() = priv.publicKey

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
