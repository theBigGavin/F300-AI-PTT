package com.f300.aiptt

import android.content.Context
import android.view.KeyEvent
import org.json.JSONObject
import java.io.File

/** R198 production HTTPS update baseline; remote-upgrade only, does not expose DSH APIs. */
internal const val PRODUCTION_UPDATE_URL = "https://f300.hermes.cc.cd/update-manifest.json"
internal const val LEGACY_LOCAL_UPDATE_URL = "http://127.0.0.1:18080/update-manifest.json"
internal fun normalizeConfiguredUpdateUrl(saved: String): String = saved.trim().let { value ->
    if (value.isBlank() || value == LEGACY_LOCAL_UPDATE_URL) PRODUCTION_UPDATE_URL else value
}

data class AppConfig(
    val baseUrl: String = "https://api.openai.com/v1",
    val apiKey: String = "",
    val model: String = "",
    val systemPrompt: String = "你是简洁可靠的语音助手。回答适合朗读，默认使用中文，不使用 Markdown 表格。",
    val testMode: Boolean = false,
    val updateUrl: String = PRODUCTION_UPDATE_URL,
    /** Optional HTTPS (or loopback HTTP for tests) endpoint that receives the exported audit anchor JSON. */
    val auditAnchorUrl: String = "",
    /** Optional bearer token for auditAnchorUrl (kept only in private config.json; never logged or exported). */
    val auditAnchorToken: String = "",
    /**
     * Optional PEM CA bundle that pins the auditAnchorUrl server certificate (empty = Android system
     * trust store). Needed when the management endpoint uses a private CA or a chain the old F300
     * trust store does not include; kept only in private config.json and never logged/exported.
     */
    val auditAnchorCaPem: String = "",
    val kioskExitPin: String = "",
    val kioskExitPinHash: String = "",
    /** Optional operator switch for cached "thinking" filler phrases in long TTS replies (default on). */
    val fillerEnabled: Boolean = true,
    val pttKey: Int = KeyEvent.KEYCODE_F9,
    val confirmKey: Int = KeyEvent.KEYCODE_F10,
    val editKey: Int = KeyEvent.KEYCODE_F11,
    val loadError: String? = null,
) {
    val isAiConfigured: Boolean
        get() = testMode || (baseUrl.isNotBlank() && apiKey.isNotBlank() && model.isNotBlank())

    companion object {
        private fun privateConfigFile(context: Context): File = File(context.filesDir, "config.json")

        fun load(context: Context): AppConfig {
            val privateFile = privateConfigFile(context)
            val externalFile = externalConfigFile(context)
            // One-time bootstrap: a config placed in the legacy external location is imported into
            // app-private storage and the external copy is removed. Once a private config exists it
            // is authoritative; a stray external file is deleted so another app/ADB cannot rewrite
            // baseUrl, updateUrl or the API key after provisioning.
            try {
                if (!privateFile.isFile && externalFile.isFile && externalFile.canonicalFile != privateFile.canonicalFile) {
                    externalFile.copyTo(privateFile, overwrite = true)
                    privateFile.setReadable(false, false)
                    privateFile.setReadable(true, true)
                    privateFile.setWritable(false, false)
                    privateFile.setWritable(true, true)
                }
                if (privateFile.isFile && externalFile.isFile && externalFile.canonicalFile != privateFile.canonicalFile) {
                    externalFile.delete()
                }
            } catch (_: Throwable) {
                // Fall through to whichever readable file is available.
            }
            val file = when {
                privateFile.isFile -> privateFile
                externalFile.isFile -> externalFile
                else -> return AppConfig()
            }
            return try {
                val root = JSONObject(file.readText(Charsets.UTF_8))
                val keys = root.optJSONObject("keys") ?: JSONObject()
                val plainPin = root.optString("kioskExitPin", "").trim()
                var pinValue = plainPin
                var pinHash = root.optString("kioskExitPinHash", "").trim()
                val hadExistingHash = KioskPinHash.isHashed(pinHash)
            // Provisioning/rotation accepts a plaintext kioskExitPin; persist only its salted
            // PBKDF2 hash in the private config immediately (replacing any older hash). If the
            // rewrite fails we keep the plaintext value in memory so the operator can still
            // leave Kiosk.
            // A valid plaintext PIN always wins (verifyPin checks plaintext first), so migrate it
            // even when an older hash is already present: this is both first-run provisioning and
            // the supported operator PIN rotation path. The old hash is replaced and the plaintext
            // field is removed from the private file immediately.
            if (KioskExitPolicy.isValidPin(plainPin) && privateFile.isFile) {
                    val migrated = migratePinToHash(privateFile, root, plainPin)
                    if (migrated != null) {
                        pinValue = ""
                        pinHash = migrated
                        KioskAuditLog.record(
                            File(privateFile.parentFile, KioskAuditLog.FILE_NAME),
                            "pin_migrated",
                            "replaced_existing_hash=$hadExistingHash",
                            chainFile = File(privateFile.parentFile, KioskAuditLog.CHAIN_FILE),
                            signer = AndroidKeyStoreAuditSigner,
                        )
                    }
                }
                AppConfig(
                    baseUrl = root.optString("baseUrl", "https://api.openai.com/v1").trim(),
                    apiKey = root.optString("apiKey").trim(),
                    model = root.optString("model").trim(),
                    systemPrompt = root.optString(
                        "systemPrompt",
                        "你是简洁可靠的语音助手。回答适合朗读，默认使用中文，不使用 Markdown 表格。"
                    ),
                    testMode = root.optBoolean("testMode", false),
                    // Existing kiosk installations were provisioned with the USB/local test update
                    // source. Build 39 bootstraps them once onto the production HTTPS static host;
                    // future builds are delivered through the signed remote manifest.
                    updateUrl = normalizeConfiguredUpdateUrl(root.optString("updateUrl", "")),
                    auditAnchorUrl = root.optString("auditAnchorUrl", "").trim(),
                    auditAnchorToken = root.optString("auditAnchorToken", "").trim(),
                    auditAnchorCaPem = root.optString("auditAnchorCaPem", "").trim(),
                    kioskExitPin = pinValue,
                    kioskExitPinHash = pinHash,
                    fillerEnabled = root.optBoolean("fillerEnabled", true),
                    pttKey = keys.optInt("ptt", KeyEvent.KEYCODE_F9),
                    confirmKey = keys.optInt("confirm", KeyEvent.KEYCODE_F10),
                    editKey = keys.optInt("edit", KeyEvent.KEYCODE_F11),
                )
            } catch (error: Exception) {
                AppConfig(loadError = "config.json 格式错误：${error.message ?: "无法读取"}")
            }
        }

        fun externalConfigFile(context: Context): File =
            File(context.getExternalFilesDir(null) ?: context.filesDir, "config.json")

        /**
         * Persists the operator filler switch in the private config without touching any other
         * field. Loading first performs the same external-import / PIN-migration steps as normal
         * startup; the rewrite itself uses a temp file + rename and owner-only permissions.
         * TtsEngineService reads the value before each pipeline run, so the next reply follows it.
         */
        fun setFillerEnabled(context: Context, enabled: Boolean): Boolean {
            return try {
                load(context)
                val privateFile = privateConfigFile(context)
                val existing = if (privateFile.isFile) privateFile.readText(Charsets.UTF_8) else null
                val updated = ConfigJsonPatch.withFillerEnabled(existing, enabled) ?: return false
                val temp = File(privateFile.parentFile, "config.json.toggle.tmp")
                temp.writeText(updated, Charsets.UTF_8)
                temp.setReadable(false, false); temp.setReadable(true, true)
                temp.setWritable(false, false); temp.setWritable(true, true)
                if (!temp.renameTo(privateFile)) {
                    temp.delete()
                    return false
                }
                privateFile.setReadable(false, false); privateFile.setReadable(true, true)
                privateFile.setWritable(false, false); privateFile.setWritable(true, true)
                true
            } catch (_: Throwable) {
                false
            }
        }

        /**
         * Replaces `kioskExitPin` with `kioskExitPinHash` in the private config using a temp file
         * and rename, preserving every other field and the owner-only permissions. Returns the
         * derived hash on success, or null when the file could not be rewritten safely.
         */
        private fun migratePinToHash(privateFile: File, root: JSONObject, plainPin: String): String? {
            return try {
                val hash = KioskPinHash.derive(plainPin)
                val updated = JSONObject(root.toString())
                updated.remove("kioskExitPin")
                updated.put("kioskExitPinHash", hash)
                val temp = File(privateFile.parentFile, "config.json.migrate.tmp")
                temp.writeText(updated.toString(2), Charsets.UTF_8)
                temp.setReadable(false, false); temp.setReadable(true, true)
                temp.setWritable(false, false); temp.setWritable(true, true)
                if (!temp.renameTo(privateFile)) {
                    temp.delete()
                    return null
                }
                privateFile.setReadable(false, false); privateFile.setReadable(true, true)
                privateFile.setWritable(false, false); privateFile.setWritable(true, true)
                hash
            } catch (_: Throwable) {
                null
            }
        }
    }
}
