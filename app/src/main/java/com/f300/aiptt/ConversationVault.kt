package com.f300.aiptt

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AndroidKeyStore AES-256-GCM protection for local conversation history. The chat log contains
 * user voice transcripts and assistant replies, so it must not sit as plaintext XML on the device.
 * Legacy plaintext `messages` is migrated to `messages_enc` on first read and removed. A decrypt
 * failure (e.g. a backup restored on another device) is treated as an empty history, never as
 * plaintext fallback; the undecryptable ciphertext is left in place for diagnosis.
 */
internal class ConversationVault(
    context: Context,
    private val prefsName: String = PREF_NAME,
    private val alias: String = DEFAULT_ALIAS,
) {
    private val app = context.applicationContext
    private val prefs get() = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    fun load(): String? {
        val stored = prefs.getString(KEY_ENC, null)
        if (stored != null) {
            return try {
                decrypt(stored)
            } catch (error: Throwable) {
                Log.w(TAG, "Unable to decrypt conversation vault; treating history as empty", error)
                null
            }
        }
        val legacy = prefs.getString(KEY_LEGACY, null) ?: return null
        return try {
            save(legacy)
            legacy
        } catch (error: Throwable) {
            Log.w(TAG, "Unable to migrate legacy plaintext conversation to encrypted vault", error)
            legacy
        }
    }

    fun save(plain: String) {
        val encrypted = encrypt(plain)
        if (!prefs.edit().putString(KEY_ENC, encrypted).remove(KEY_LEGACY).commit()) {
            throw IllegalStateException("无法保存加密的对话记录")
        }
    }

    fun clear() {
        prefs.edit().remove(KEY_ENC).remove(KEY_LEGACY).commit()
    }

    /** Test-only helper: removes the vault preference file and its Keystore key. */
    fun wipeForTest() {
        prefs.edit().clear().commit()
        try {
            val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
        } catch (_: Throwable) {
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        require(iv.size == IV_BYTES) { "unexpected GCM IV length" }
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        require(combined.size > IV_BYTES + TAG_BYTES) { "invalid vault payload" }
        val iv = combined.copyOfRange(0, IV_BYTES)
        val ciphertext = combined.copyOfRange(IV_BYTES, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    companion object {
        private const val TAG = "F300ConversationVault"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val TAG_BYTES = TAG_BITS / 8
        private const val PREF_NAME = "conversation"
        internal const val DEFAULT_ALIAS = "f300_conversation_vault_v1"
        internal const val KEY_ENC = "messages_enc"
        internal const val KEY_LEGACY = "messages"
    }
}
