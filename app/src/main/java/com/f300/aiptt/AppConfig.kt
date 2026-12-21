package com.f300.aiptt

import android.content.Context
import android.view.KeyEvent
import org.json.JSONObject
import java.io.File

data class AppConfig(
    val baseUrl: String = "https://api.openai.com/v1",
    val apiKey: String = "",
    val model: String = "",
    val systemPrompt: String = "你是简洁可靠的语音助手。回答适合朗读，默认使用中文，不使用 Markdown 表格。",
    val testMode: Boolean = false,
    val updateUrl: String = "",
    val kioskExitPin: String = "",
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
                AppConfig(
                    baseUrl = root.optString("baseUrl", "https://api.openai.com/v1").trim(),
                    apiKey = root.optString("apiKey").trim(),
                    model = root.optString("model").trim(),
                    systemPrompt = root.optString(
                        "systemPrompt",
                        "你是简洁可靠的语音助手。回答适合朗读，默认使用中文，不使用 Markdown 表格。"
                    ),
                    testMode = root.optBoolean("testMode", false),
                    updateUrl = root.optString("updateUrl", "").trim(),
                    kioskExitPin = root.optString("kioskExitPin", "").trim(),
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
    }
}
