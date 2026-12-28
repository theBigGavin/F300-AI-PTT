package com.f300.aiptt

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

internal data class DshOfficialReceipt(val ok: Boolean, val requestId: String = "", val errorCode: String = "", val errorMessage: String = "")

/**
 * R190 Android transport for the officially derived endpoints. It never creates an assistant
 * reply: prompt() returns only the controller receipt and events() forwards official frames to
 * the projection layer. The legacy /v1/chat/completions client remains separate during migration.
 */
internal class DshOfficialSessionClient {
    @Volatile private var activeStream: Call? = null
    fun cancelActive() { try { activeStream?.cancel() } catch (_: Throwable) {} }
    private val oneShot = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).build()
    private val stream = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).callTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false).build()

    private fun root(baseUrl: String): String {
        var root = baseUrl.trimEnd('/')
        if (root.endsWith("/chat/completions")) root = root.removeSuffix("/chat/completions")
        if (root.endsWith("/v1")) root = root.removeSuffix("/v1")
        return root
    }

    /** Submit only queue input to the selected official session. Never auto-retries. */
    fun prompt(config: AppConfig, sessionId: String, text: String): DshOfficialReceipt {
        if (config.testMode) return DshOfficialReceipt(false, errorCode = "test_mode", errorMessage = "本机测试模式不提交 DSH 会话。")
        if (sessionId.isBlank() || text.isBlank()) return DshOfficialReceipt(false, errorCode = "invalid_prompt", errorMessage = "当前会话或语音文字为空。")
        return try {
            val body = JSONObject().put("sessionId", sessionId).put("text", text).put("mode", "queue").toString()
            val request = Request.Builder().url(root(config.baseUrl) + "/shengtan/official/prompt")
                .header("Authorization", "Bearer ${config.apiKey}")
                .post(body.toByteArray(Charsets.UTF_8).toRequestBody("application/json".toMediaType())).build()
            oneShot.newCall(request).execute().use { response ->
                val json = try { JSONObject(response.body?.string().orEmpty()) } catch (_: Throwable) { JSONObject() }
                if (response.isSuccessful && json.optString("status") == "ok" && json.optBoolean("accepted", false) && json.optString("requestId").isNotBlank() && json.optString("sessionId") == sessionId) {
                    DshOfficialReceipt(true, requestId = json.optString("requestId"))
                } else {
                    val e = json.optJSONObject("error")
                    DshOfficialReceipt(false, errorCode = e?.optString("code").orEmpty().ifBlank { "http_${response.code}" }, errorMessage = e?.optString("message").orEmpty().ifBlank { "官方会话未确认接受这次输入。" })
                }
            }
        } catch (_: Throwable) {
            DshOfficialReceipt(false, errorCode = "transport_unconfirmed", errorMessage = "提交结果未确认，未自动重试；请以官方会话事件为准。")
        }
    }

    /** Blocking reader intended for a dedicated background executor. Cancel the returned call to stop. */
    fun events(config: AppConfig, sessionId: String, onFrame: (DshOfficialSnapshot?, DshOfficialDelta?) -> Unit, onEnd: (Throwable?) -> Unit): Call {
        val encoded = URLEncoder.encode(sessionId, "UTF-8")
        val request = Request.Builder().url(root(config.baseUrl) + "/shengtan/official/events?sessionId=$encoded")
            .header("Authorization", "Bearer ${config.apiKey}").header("Accept", "application/x-ndjson").get().build()
        val call = stream.newCall(request)
        activeStream = call
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("官方会话事件流未建立（HTTP ${response.code}）")
                if (response.body?.contentType()?.toString()?.startsWith("application/x-ndjson") != true) throw IOException("官方会话事件流类型不正确")
                val source = response.body?.source() ?: throw IOException("官方会话事件流没有内容")
                while (!call.isCanceled()) {
                    val line = source.readUtf8Line() ?: break
                    if (line.isBlank()) continue
                    try {
                        if (JSONObject(line).has("error")) throw IOException("官方会话事件流报告中断")
                    } catch (_: org.json.JSONException) { throw IOException("官方会话事件流格式错误") }
                    val parsed = DshOfficialProtocol.parseRelayLine(line) ?: throw IOException("官方会话事件流帧无法识别")
                    onFrame(parsed.first, parsed.second)
                }
                onEnd(null)
            }
        } catch (error: Throwable) {
            onEnd(if (call.isCanceled()) null else error)
        } finally {
            if (activeStream === call) activeStream = null
        }
        return call
    }
}
