package com.f300.aiptt

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class OpenAiClient {
    @Volatile private var activeConnection: HttpURLConnection? = null

    fun cancel() {
        activeConnection?.disconnect()
    }

    fun chat(config: AppConfig, history: List<ChatMessage>, userText: String): String {
        if (config.testMode) {
            return "本机测试回复，不是 AI 内容。离线识别和播报流程已走到这里。你刚才说的是：$userText"
        }
        if (!config.isAiConfigured) {
            throw IOException("尚未配置 AI 接口。请通过 config.json 设置接口地址、密钥和模型。")
        }

        val endpoint = if (config.baseUrl.endsWith("/chat/completions")) {
            config.baseUrl
        } else {
            config.baseUrl.trimEnd('/') + "/chat/completions"
        }
        val body = JSONObject()
            .put("model", config.model)
            .put("temperature", 0.6)
            .put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", config.systemPrompt))
                history.takeLast(12).forEach {
                    put(JSONObject().put("role", it.role).put("content", it.content))
                }
                put(JSONObject().put("role", "user").put("content", userText))
            })
            .toString()

        val connection = URL(endpoint).openConnection() as HttpURLConnection
        activeConnection = connection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 60_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val detail = try {
                    JSONObject(response).optJSONObject("error")?.optString("message").orEmpty()
                } catch (_: Exception) { "" }
                throw IOException("AI 接口返回 HTTP $code${if (detail.isBlank()) "" else "：$detail"}")
            }
            return parseResponse(response)
        } finally {
            activeConnection = null
            connection.disconnect()
        }
    }

    companion object {
        @JvmStatic
        fun parseResponse(response: String): String {
            val message = JSONObject(response)
                .getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message")
            val content = message.opt("content")
            val text = when (content) {
                is String -> content
                is JSONArray -> buildString {
                    for (index in 0 until content.length()) {
                        val part = content.optJSONObject(index) ?: continue
                        append(part.optString("text"))
                    }
                }
                else -> ""
            }.trim()
            if (text.isBlank()) throw IOException("AI 返回了空回答")
            return text
        }
    }
}
