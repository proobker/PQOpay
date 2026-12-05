package com.pqopay.core.crypto

import com.pqopay.core.ByteReader
import com.pqopay.core.ByteWriter
import com.pqopay.core.MalformedDataException
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA3Digest
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMExtractor
import org.bouncycastle.pqc.crypto.mlkem.MLKEMGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyPairGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPublicKeyParameters
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class KemKey(seed: ByteArray) {
    private val seed = seed.copyOf()
    internal val mlkem: MLKEMPrivateKeyParameters
    internal val x25519: X25519PrivateKeyParameters

    init {
        require(seed.size == SEED_SIZE) { "expected a $SEED_SIZE byte seed" }
        mlkem = MLKEMPrivateKeyParameters(PARAMS, seed.copyOfRange(0, 64))
        x25519 = X25519PrivateKeyParameters(seed, 64)
    }

    val publicKey: ByteArray get() = mlkem.publicKey + x25519.generatePublicKey().encoded

    fun seedBytes(): ByteArray = seed.copyOf()

    fun open(sealed: ByteArray, context: String): ByteArray = SealedBox.open(this, sealed, context)

    companion object {
        const val SEED_SIZE = 96
        const val PUBLIC_KEY_SIZE = 1184 + 32
        internal val PARAMS: MLKEMParameters = MLKEMParameters.ml_kem_768

        fun generate(rng: SecureRandom = SecureRandom()): KemKey {
            val gen = MLKEMKeyPairGenerator()
            gen.init(MLKEMKeyGenerationParameters(rng, PARAMS))
            val kemSeed = (gen.generateKeyPair().private as MLKEMPrivateKeyParameters).seed
            val xKey = X25519PrivateKeyParameters(rng).encoded
            return KemKey(kemSeed + xKey)
        }
    }
}

class DecryptionException(message: String) : Exception(message)

object SealedBox {
    private const val VERSION = 1
    private const val X_SIZE = 32
    private const val KEM_CT_SIZE = 1088
    const val OVERHEAD = 1 + X_SIZE + KEM_CT_SIZE + 16

    private val TAG = "PQO-SEAL-1".toByteArray()
    private val random = SecureRandom()

    fun seal(recipientPublicKey: ByteArray, plaintext: ByteArray, context: String): ByteArray {
        require(recipientPublicKey.size == KemKey.PUBLIC_KEY_SIZE) { "not a PQOpay encryption key" }
        val kemPub = MLKEMPublicKeyParameters(KemKey.PARAMS, recipientPublicKey.copyOfRange(0, 1184))
        val xPub = X25519PublicKeyParameters(recipientPublicKey, 1184)

        val encapsulated = MLKEMGenerator(random).generateEncapsulated(kemPub)
        val ephemeral = X25519PrivateKeyParameters(random)
        val ephemeralPub = ephemeral.generatePublicKey().encoded
        val xSecret = x25519(ephemeral, xPub)

        val (key, nonce) = derive(encapsulated.secret, xSecret, ephemeralPub, encapsulated.encapsulation, recipientPublicKey)
        val ciphertext = aes(Cipher.ENCRYPT_MODE, key, nonce, context, plaintext)

        return ByteWriter(OVERHEAD + plaintext.size)
            .u8(VERSION)
            .raw(ephemeralPub)
            .raw(encapsulated.encapsulation)
            .raw(ciphertext)
            .toByteArray()
    }

    internal fun open(key: KemKey, sealed: ByteArray, context: String): ByteArray {
        val r = ByteReader(sealed)
        try {
            if (r.u8() != VERSION) throw DecryptionException("unknown box version")
            val ephemeralPub = r.raw(X_SIZE)
            val kemCt = r.raw(KEM_CT_SIZE)
            val ciphertext = r.raw(r.remaining)

            val kemSecret = MLKEMExtractor(key.mlkem).extractSecret(kemCt)
            val xSecret = x25519(key.x25519, X25519PublicKeyParameters(ephemeralPub, 0))
            val (aesKey, nonce) = derive(kemSecret, xSecret, ephemeralPub, kemCt, key.publicKey)
            return aes(Cipher.DECRYPT_MODE, aesKey, nonce, context, ciphertext)
        } catch (e: MalformedDataException) {
            throw DecryptionException("truncated box")
        } catch (e: GeneralSecurityException) {
            throw DecryptionException("box does not open with this key")
        // X25519Agreement throws this for low-order points.
        } catch (e: IllegalStateException) {
            throw DecryptionException("bad ephemeral key")
        }
    }

    private fun x25519(priv: X25519PrivateKeyParameters, pub: X25519PublicKeyParameters): ByteArray {
        val agreement = X25519Agreement()
        agreement.init(priv)
        return ByteArray(agreement.agreementSize).also { agreement.calculateAgreement(pub, it, 0) }
    }

    private fun derive(
        kemSecret: ByteArray, xSecret: ByteArray, ephemeralPub: ByteArray, kemCt: ByteArray, recipient: ByteArray,
    ): Pair<ByteArray, ByteArray> {
        val d = SHA3Digest(512)
        for (part in listOf(TAG, kemSecret, xSecret, ephemeralPub, kemCt, recipient)) d.update(part, 0, part.size)
        val out = ByteArray(64).also { d.doFinal(it, 0) }
        return out.copyOfRange(0, 32) to out.copyOfRange(32, 44)
    }

    private fun aes(mode: Int, key: ByteArray, nonce: ByteArray, context: String, input: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(context.toByteArray())
        return cipher.doFinal(input)
    }
}
