package com.pqopay.app

import android.content.Context
import com.pqopay.core.crypto.Sha3
import com.pqopay.core.toHex
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * SAMPLE login, not real authentication. It keeps a name, phone number and a PIN hash on
 * this phone and gates the app behind the PIN. Nothing is checked by the server, there's
 * no OTP or KYC, and anyone with root access to the phone can read or reset it. The
 * wallet's real security is still its signing key, sealed by the Android Keystore.
 */
class SampleAuth(context: Context) {
    private val prefs = context.getSharedPreferences("sample_auth", Context.MODE_PRIVATE)

    val hasProfile: Boolean get() = prefs.contains(KEY_HASH)
    val name: String get() = prefs.getString(KEY_NAME, "").orEmpty()
    val phone: String get() = prefs.getString(KEY_PHONE, "").orEmpty()

    fun create(name: String, phone: String, pin: String) {
        require(isValidPin(pin)) { "PIN must be $PIN_LENGTH digits" }
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        prefs.edit()
            .putString(KEY_NAME, name.trim())
            .putString(KEY_PHONE, phone)
            .putString(KEY_SALT, salt.toHex())
            .putString(KEY_HASH, hash(salt.toHex(), pin))
            .putInt(KEY_FAILS, 0)
            .putLong(KEY_LOCKED_UNTIL, 0)
            .apply()
    }

    sealed interface Result {
        data object Ok : Result
        data class Wrong(val attemptsLeft: Int) : Result
        data class LockedOut(val seconds: Long) : Result
    }

    fun check(pin: String, nowMs: Long = System.currentTimeMillis()): Result {
        val lockedUntil = prefs.getLong(KEY_LOCKED_UNTIL, 0)
        if (nowMs < lockedUntil) return Result.LockedOut((lockedUntil - nowMs + 999) / 1000)

        val expected = prefs.getString(KEY_HASH, null) ?: return Result.Wrong(0)
        val actual = hash(prefs.getString(KEY_SALT, "").orEmpty(), pin)
        if (MessageDigest.isEqual(expected.toByteArray(), actual.toByteArray())) {
            prefs.edit().putInt(KEY_FAILS, 0).apply()
            return Result.Ok
        }

        val fails = prefs.getInt(KEY_FAILS, 0) + 1
        return if (fails >= MAX_ATTEMPTS) {
            prefs.edit().putInt(KEY_FAILS, 0).putLong(KEY_LOCKED_UNTIL, nowMs + LOCKOUT_MS).apply()
            Result.LockedOut(LOCKOUT_MS / 1000)
        } else {
            prefs.edit().putInt(KEY_FAILS, fails).apply()
            Result.Wrong(MAX_ATTEMPTS - fails)
        }
    }

    private fun hash(saltHex: String, pin: String) = Sha3.hash("$saltHex:$pin".toByteArray()).toHex()

    companion object {
        const val PIN_LENGTH = 4
        private const val MAX_ATTEMPTS = 5
        private const val LOCKOUT_MS = 30_000L

        private const val KEY_NAME = "name"
        private const val KEY_PHONE = "phone"
        private const val KEY_SALT = "salt"
        private const val KEY_HASH = "pin_hash"
        private const val KEY_FAILS = "fails"
        private const val KEY_LOCKED_UNTIL = "locked_until"

        fun isValidPin(pin: String) = pin.length == PIN_LENGTH && pin.all(Char::isDigit)

        /** Nepali mobile numbers: 10 digits starting with 97 or 98. */
        fun isValidPhone(phone: String) = phone.length == 10 && phone.all(Char::isDigit) && (phone.startsWith("98") || phone.startsWith("97"))
    }
}
