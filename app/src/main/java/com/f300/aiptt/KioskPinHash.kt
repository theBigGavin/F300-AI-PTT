package com.f300.aiptt

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Salted PBKDF2-HMAC-SHA1 storage for the operator Kiosk exit PIN. A plaintext `kioskExitPin`
 * is accepted for provisioning and migrated once to `kioskExitPinHash`; the private config never
 * keeps the plaintext afterwards. Format: `pbkdf2-sha1$<iterations>$<saltHex>$<hashHex>`.
 *
 * A 4-8 digit PIN still has limited entropy; this protects against casual plaintext disclosure
 * and makes offline guessing slower, not against a determined attacker with the device.
 */
internal object KioskPinHash {
    private const val ALGORITHM = "PBKDF2WithHmacSHA1"
    private const val PREFIX = "pbkdf2-sha1"
    // Kept moderate so a 30,000-iteration derivation stays responsive on the ARMv7 test device;
    // a 4-8 digit PIN has limited entropy regardless, so this is defense in depth, not a KDF
    // strength claim.
    const val ITERATIONS = 30_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val HASH_BYTES = 32
    private val SALT = SecureRandom()

    fun isHashed(value: String): Boolean {
        val parts = value.split('$')
        return parts.size == 4 && parts[0] == PREFIX && parts[1].toIntOrNull()?.let { it in 10_000..2_000_000 } == true &&
            parts[2].length == SALT_BYTES * 2 && parts[3].length == HASH_BYTES * 2
    }

    fun derive(pin: String, salt: ByteArray = ByteArray(SALT_BYTES).also { SALT.nextBytes(it) }): String {
        val hash = pbkdf2(pin, salt, ITERATIONS)
        return "$PREFIX\$$ITERATIONS\$${hex(salt)}\$${hex(hash)}"
    }

    fun verify(pin: String, encoded: String): Boolean {
        if (!isHashed(encoded)) return false
        return try {
            val parts = encoded.split('$')
            val iterations = parts[1].toInt()
            val salt = unhex(parts[2]) ?: return false
            val expected = unhex(parts[3]) ?: return false
            val actual = pbkdf2(pin, salt, iterations)
            MessageDigest.isEqual(actual, expected)
        } catch (_: Exception) {
            false
        }
    }

    private fun pbkdf2(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun hex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) out.append("%02x".format(b.toInt() and 0xff))
        return out.toString()
    }

    private fun unhex(text: String): ByteArray? {
        if (text.length % 2 != 0) return null
        val out = ByteArray(text.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(text[i * 2], 16)
            val lo = Character.digit(text[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
