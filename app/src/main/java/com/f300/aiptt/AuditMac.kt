package com.f300.aiptt

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * Optional device-bound keyed authentication for Kiosk audit chain records.
 *
 * `KioskAuditLog` stays a pure JVM object; tests inject a deterministic HMAC signer. Production
 * callers pass [AndroidKeyStoreAuditSigner], whose 256-bit HMAC-SHA256 key is generated inside
 * Android Keystore and is not exportable as raw key material.
 */
internal fun interface AuditMacSigner {
    /** Returns lowercase hex HMAC-SHA256 over [message], or null when signing is unavailable. */
    fun macHex(message: String): String?
}

/**
 * Android Keystore-backed HMAC-SHA256 signer for the Kiosk audit chain.
 *
 * Key alias `f300_kiosk_audit_hmac_v1` is created on first use with PURPOSE_SIGN + SHA-256 and is
 * non-exportable. A root attacker who recomputes the unkeyed SHA-256 chain/head cannot produce
 * matching MACs without using this device's Keystore key. Local rollback/downgrade or deletion of
 * app data is still detectable only through the absence/reset of the audit trail; external
 * anchoring remains the complement for rollback resistance.
 */
internal object AndroidKeyStoreAuditSigner : AuditMacSigner {
    private const val TAG = "F300KioskAudit"
    const val KEY_ALIAS = "f300_kiosk_audit_hmac_v1"
    private const val PROVIDER = "AndroidKeyStore"
    private val lock = Any()
    @Volatile private var cached: SecretKey? = null

    private fun key(): SecretKey {
        cached?.let { return it }
        synchronized(lock) {
            cached?.let { return it }
            val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
            val existing = store.getKey(KEY_ALIAS, null) as? SecretKey
            val resolved = existing ?: run {
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, PROVIDER)
                generator.init(
                    KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setKeySize(256)
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .build()
                )
                generator.generateKey()
            }
            cached = resolved
            return resolved
        }
    }

    /** True once this install has generated (or found) the device audit HMAC key. */
    fun hasKey(): Boolean = try {
        if (cached != null) true else {
            val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
            store.containsAlias(KEY_ALIAS)
        }
    } catch (_: Throwable) {
        false
    }

    override fun macHex(message: String): String? = try {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(key())
        mac.doFinal(message.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    } catch (error: Throwable) {
        Log.w(TAG, "Keystore audit MAC unavailable: ${error.javaClass.simpleName}")
        null
    }
}
