package com.f300.aiptt

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * OpenAI-compatible chat client for direct API mode and the bound DSH Agent. OkHttp is used so
 * an in-flight turn can be really cancelled (closing the socket and unblocking the reader);
 * HttpURLConnection.disconnect() alone does not reliably interrupt a blocked read.
 */
data class ChatResult(val reply: String, val sessionId: String = "", val sessionReset: Boolean = false)

class OpenAiClient(private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS) {
    @Volatile private var activeCall: Call? = null

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        // Agent turns can legitimately run for minutes (tools/reasoning); do not force the request
        // to fail on a client-side read timeout. 0 disables OkHttp's read timeout: the turn ends
        // when the reply arrives, the network fails, or the user cancels (B / 取消发送).
        .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()
    /** Bounded control-plane client for short DSH HTTP calls (catalog, model switch, …). */
    private val controlClient = client.newBuilder()
        .readTimeout(CONTROL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(CONTROL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    fun cancel() {
        val call = activeCall
        activeCall = null
        try { call?.cancel() } catch (_: Throwable) {}
    }

    fun chat(config: AppConfig, history: List<ChatMessage>, userText: String): String =
        chatWithSession(config, history, userText).reply

    /**
     * Same OpenAI-compatible call, with optional sticky DSH session/workspace selection headers.
     * The server returns its actual session id in X-DSH-Session-Id and sets X-F300-Session-Reset: 1
     * when a requested session could not be resumed and a fresh one was created instead.
     */
    fun chatWithSession(
        config: AppConfig,
        history: List<ChatMessage>,
        userText: String,
        sessionId: String = "",
        workspaceId: String = "",
        turnId: String = "",
    ): ChatResult {
        if (config.testMode) {
            return ChatResult("本机测试回复，不是 AI 内容。离线识别和播报流程已走到这里。你刚才说的是：$userText")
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

        val builder = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${config.apiKey}")
            .post(body.toByteArray(Charsets.UTF_8).toRequestBody(JSON_MEDIA))
        if (sessionId.isNotBlank()) builder.header("X-F300-Session-Id", sessionId.trim())
        if (workspaceId.isNotBlank()) builder.header("X-F300-Workspace-Id", workspaceId.trim())
        if (turnId.isNotBlank()) builder.header("X-F300-Turn-Id", turnId.trim())
        val request = builder.build()
        val call = client.newCall(request)
        activeCall = call
        try {
            call.execute().use { response ->
                val code = response.code
                val responseText = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = try {
                        JSONObject(responseText).optJSONObject("error")?.optString("message").orEmpty()
                    } catch (_: Exception) { "" }
                    throw IOException("AI 接口返回 HTTP $code${if (detail.isBlank()) "" else "：$detail"}")
                }
                return ChatResult(
                    reply = parseResponse(responseText),
                    sessionId = response.header("X-DSH-Session-Id").orEmpty().trim(),
                    sessionReset = response.header("X-F300-Session-Reset") == "1",
                )
            }
        } finally {
            if (activeCall === call) activeCall = null
        }
    }

    /**
     * R143: best-effort fetch of the live turn activity (thinking / tool calls / elapsed) that the
     * bridge collects from DSH session events while the chat request is still in flight. Returns
     * null for older bridges (404) or any network/parse error; callers simply keep showing elapsed.
     */
    internal fun fetchProgress(config: AppConfig, turnId: String): TurnProgress? {
        if (config.testMode || turnId.isBlank()) return null
        return try {
            val root = bridgeRoot(config.baseUrl)
            val request = Request.Builder()
                .url("$root/shengtan/progress?turnId=" + java.net.URLEncoder.encode(turnId.trim(), "UTF-8"))
                .header("Authorization", "Bearer ${config.apiKey}")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) null else TurnProgress.fromJson(body)
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** R144: read the live DSH goal state for the current session (voice/tap goal bar). */
    internal fun fetchGoal(config: AppConfig, sessionId: String): GoalResponse {
        if (config.testMode || sessionId.isBlank()) return GoalResponse(ok = false, live = false, errorCode = "no_session", errorMessage = "当前会话尚未建立。")
        return try {
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/goal?sessionId=" + java.net.URLEncoder.encode(sessionId.trim(), "UTF-8"))
                .header("Authorization", "Bearer ${config.apiKey}")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val err = try { JSONObject(body).optJSONObject("error") } catch (_: Throwable) { null }
                    GoalResponse(ok = false, errorCode = err?.optString("code").orEmpty(), errorMessage = err?.optString("message").orEmpty().ifBlank { "HTTP ${response.code}" })
                } else GoalJson.parseGet(body)
            }
        } catch (error: Throwable) {
            GoalResponse(ok = false, live = false, errorCode = "network", errorMessage = error.message ?: error.javaClass.simpleName)
        }
    }

    /**
     * R144: start/pause/resume/complete/clear/status a goal on the live session. Returns the
     * bridge's structured response (including friendly Chinese error messages) for the goal bar
     * and spoken confirmation; never throws for expected goal errors.
     */
    internal fun controlGoal(config: AppConfig, sessionId: String, action: String, objective: String = "", maxGoalRounds: Int = 256): GoalResponse {
        if (config.testMode || sessionId.isBlank()) return GoalResponse(ok = false, live = false, errorCode = "no_session", errorMessage = "当前会话尚未建立，请先进行一次语音对话。")
        return try {
            val payload = JSONObject().put("sessionId", sessionId.trim()).put("action", action)
            if (objective.isNotBlank()) payload.put("objective", objective.trim())
            if (action == "start") payload.put("maxGoalRounds", maxGoalRounds)
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/goal")
                .header("Authorization", "Bearer ${config.apiKey}")
                .post(payload.toString().toByteArray(Charsets.UTF_8).toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                GoalJson.parsePost(body)
            }
        } catch (error: Throwable) {
            GoalResponse(ok = false, errorCode = "network", errorMessage = error.message ?: error.javaClass.simpleName)
        }
    }

    /**
     * R157: read DSH's currently routable model catalog and saved default selection through the
     * bound bridge. Unlike chat, this control call is bounded by [controlClient] so the settings
     * row never stays on "读取中" indefinitely. Expected failures come back as data.
     */
    internal fun fetchModelCatalog(config: AppConfig): DshModelResponse {
        if (config.testMode) {
            return DshModelResponse(ok = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH，无法切换模型。")
        }
        return try {
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/models")
                .header("Authorization", "Bearer ${config.apiKey}")
                .get()
                .build()
            controlClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    DshModelJson.parseCatalogResponse(body)
                } else {
                    DshModelJson.errorResponse(body, "http_${response.code}", "无法读取 DSH 模型目录（HTTP ${response.code}）。")
                }
            }
        } catch (error: Throwable) {
            DshModelResponse(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接：${error.message ?: error.javaClass.simpleName}")
        }
    }

    /**
     * R157: ask DSH to save a different default model selection. Only provider/model ids from the
     * returned catalog and an optional advertised reasoning effort id are sent; the bridge checks
     * catalog membership, writability and persistence before reporting success.
     */
    internal fun switchModel(config: AppConfig, provider: String, model: String, reasoningEffort: String = ""): DshModelResponse {
        if (config.testMode) {
            return DshModelResponse(ok = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH，无法切换模型。")
        }
        if (provider.isBlank() || model.isBlank()) {
            return DshModelResponse(ok = false, errorCode = "invalid_model", errorMessage = "请选择有效的模型。")
        }
        return try {
            val payload = JSONObject().put("provider", provider.trim()).put("model", model.trim())
            if (reasoningEffort.isNotBlank()) payload.put("reasoningEffort", reasoningEffort.trim())
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/model")
                .header("Authorization", "Bearer ${config.apiKey}")
                .post(payload.toString().toByteArray(Charsets.UTF_8).toRequestBody(JSON_MEDIA))
                .build()
            controlClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    DshModelJson.parseSwitchResponse(body)
                } else {
                    DshModelJson.errorResponse(body, "http_${response.code}", "切换模型失败（HTTP ${response.code}）。")
                }
            }
        } catch (error: Throwable) {
            DshModelResponse(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接：${error.message ?: error.javaClass.simpleName}")
        }
    }

    /** R158: read DSH's team collaboration switch for the live bound session (GET /shengtan/team). */
    internal fun fetchTeamState(config: AppConfig, sessionId: String): DshTeamResponse {
        if (config.testMode) {
            return DshTeamResponse(ok = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH，无法读取团队协作状态。")
        }
        if (sessionId.isBlank()) {
            return DshTeamResponse(ok = false, live = false, errorCode = "no_session", errorMessage = "当前会话尚未建立。")
        }
        return try {
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/team?sessionId=" + java.net.URLEncoder.encode(sessionId.trim(), "UTF-8"))
                .header("Authorization", "Bearer ${config.apiKey}")
                .get()
                .build()
            controlClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    DshTeamJson.parse(body)
                } else {
                    DshTeamJson.errorResponse(body, "http_${response.code}", "无法读取团队协作状态（HTTP ${response.code}）。")
                }
            }
        } catch (error: Throwable) {
            DshTeamResponse(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接：${error.message ?: error.javaClass.simpleName}")
        }
    }

    /**
     * R158: request DSH to save the team collaboration mode on the exact live root session.
     * The bridge reports whether the selection took effect and whether its flush was confirmed.
     */
    internal fun setTeamEnabled(config: AppConfig, sessionId: String, enabled: Boolean): DshTeamResponse {
        if (config.testMode) {
            return DshTeamResponse(ok = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH，无法切换团队协作。")
        }
        if (sessionId.isBlank()) {
            return DshTeamResponse(ok = false, live = false, errorCode = "no_session", errorMessage = "当前会话尚未建立。")
        }
        return try {
            val payload = JSONObject().put("sessionId", sessionId.trim()).put("enabled", enabled)
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/team")
                .header("Authorization", "Bearer ${config.apiKey}")
                .post(payload.toString().toByteArray(Charsets.UTF_8).toRequestBody(JSON_MEDIA))
                .build()
            controlClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    DshTeamJson.parse(body)
                } else {
                    DshTeamJson.errorResponse(body, "http_${response.code}", "切换团队协作失败（HTTP ${response.code}）。")
                }
            }
        } catch (error: Throwable) {
            DshTeamResponse(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接：${error.message ?: error.javaClass.simpleName}")
        }
    }

    /** R153: read-only host DSH attachment stats (GET /shengtan/storage); null when unavailable. */
    internal fun fetchHostStorage(config: AppConfig): JSONObject? {
        if (config.testMode) return null
        return try {
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/storage")
                .header("Authorization", "Bearer ${config.apiKey}")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val host = JSONObject(response.body?.string().orEmpty()).optJSONObject("host") ?: return null
                val attachments = host.optJSONObject("attachments") ?: return null
                val objects = attachments.optJSONObject("objects")
                val tmp = attachments.optJSONObject("tmp")
                JSONObject()
                    .put("files", objects?.optInt("files", 0) ?: 0)
                    .put("bytes", objects?.optLong("bytes", 0L) ?: 0L)
                    .put("tmpFiles", tmp?.optInt("files", 0) ?: 0)
                    .put("tmpBytes", tmp?.optLong("bytes", 0L) ?: 0L)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun bridgeRoot(baseUrl: String): String {
        var root = baseUrl.trimEnd('/')
        if (root.endsWith("/chat/completions")) root = root.removeSuffix("/chat/completions")
        if (root.endsWith("/v1")) root = root.removeSuffix("/v1")
        return root
    }

    companion object {
        /** 0 = no forced client-side read timeout; explicit user cancel or network failure ends the wait. */
        const val DEFAULT_READ_TIMEOUT_MS = 0
        private const val CONTROL_TIMEOUT_SECONDS = 20L
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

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
