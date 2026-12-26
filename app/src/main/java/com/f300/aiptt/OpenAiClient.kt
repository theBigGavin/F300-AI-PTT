package com.f300.aiptt

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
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
        // Control calls are short and idempotent. The base chat client forbids retries, but a
        // stale keep-alive or a dropped tunnel stream must not surface as a failed model/team/
        // context refresh; OkHttp may safely retry GETs and same-value saves on a new connection.
        .retryOnConnectionFailure(true)
        .build()
    /** Compaction may summarize a large history; allow the bridge's own 10-minute timeout to answer. */
    private val compactionClient = client.newBuilder()
        .readTimeout(COMPACTION_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(COMPACTION_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /** R172: approval decisions are one-shot; never transparently retry an uncertain submission. */
    private val approvalClient = client.newBuilder()
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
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
        } catch (_: Throwable) {
            DshModelResponse(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接，请稍后重试。")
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
        } catch (_: Throwable) {
            DshModelResponse(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接，切换结果未确认；请刷新模型目录后再试。")
        }
    }

    /** R163: read the model choice owned by the exact live DSH session (`agent.model.current()`). */
    internal fun fetchSessionModel(config: AppConfig, sessionId: String): DshSessionModelResponse {
        if (config.testMode) {
            return DshSessionModelResponse(ok = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH，无法读取会话模型。")
        }
        if (sessionId.isBlank()) {
            return DshSessionModelResponse(ok = false, errorCode = "no_session", errorMessage = "当前会话尚未建立。")
        }
        return try {
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/session-model?sessionId=" + java.net.URLEncoder.encode(sessionId.trim(), "UTF-8"))
                .header("Authorization", "Bearer ${config.apiKey}")
                .get()
                .build()
            controlClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) DshSessionModelJson.parse(body)
                else DshSessionModelJson.errorResponse(body, "http_${response.code}", "无法读取当前会话模型（HTTP ${response.code}）。")
            }
        } catch (_: Throwable) {
            DshSessionModelResponse(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接，请稍后重试。")
        }
    }

    /**
     * R163: record a model choice for one live session only. The bridge validates the live catalog
     * and reads `agent.model.current()` back; global `agentDefaultModel` is never changed.
     */
    internal fun switchSessionModel(
        config: AppConfig,
        sessionId: String,
        provider: String,
        model: String,
        reasoningEffort: String = "",
    ): DshSessionModelResponse {
        if (config.testMode) {
            return DshSessionModelResponse(ok = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH，无法切换会话模型。")
        }
        if (sessionId.isBlank()) {
            return DshSessionModelResponse(ok = false, errorCode = "no_session", errorMessage = "当前会话尚未建立。")
        }
        if (provider.isBlank() || model.isBlank()) {
            return DshSessionModelResponse(ok = false, errorCode = "invalid_model", errorMessage = "请选择有效的模型。")
        }
        return try {
            val payload = JSONObject().put("sessionId", sessionId.trim()).put("provider", provider.trim()).put("model", model.trim())
            if (reasoningEffort.isNotBlank()) payload.put("reasoningEffort", reasoningEffort.trim())
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/session-model")
                .header("Authorization", "Bearer ${config.apiKey}")
                .post(payload.toString().toByteArray(Charsets.UTF_8).toRequestBody(JSON_MEDIA))
                .build()
            controlClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) DshSessionModelJson.parse(body)
                else DshSessionModelJson.errorResponse(body, "http_${response.code}", "切换当前会话模型失败（HTTP ${response.code}）。")
            }
        } catch (_: Throwable) {
            DshSessionModelResponse(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接，会话模型切换结果未确认；请稍后刷新。")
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
        } catch (_: Throwable) {
            DshTeamResponse(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接，请稍后重试。")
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
        } catch (_: Throwable) {
            DshTeamResponse(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接，切换结果未确认；请稍后刷新团队协作状态。")
        }
    }

    /** R159: read live context pressure and whether manual compaction is available. */
    internal fun fetchContextStatus(config: AppConfig, sessionId: String): DshContextStatus {
        if (config.testMode) {
            return DshContextStatus(ok = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH，无法读取上下文占用。")
        }
        if (sessionId.isBlank()) {
            return DshContextStatus(ok = false, errorCode = "no_session", errorMessage = "当前会话尚未建立。")
        }
        return try {
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/context?sessionId=" + java.net.URLEncoder.encode(sessionId.trim(), "UTF-8"))
                .header("Authorization", "Bearer ${config.apiKey}")
                .get()
                .build()
            controlClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    DshContextJson.parseStatus(body)
                } else {
                    val parsed = DshContextJson.parseStatus(body)
                    DshContextStatus(
                        ok = false,
                        errorCode = parsed.errorCode.ifBlank { "http_${response.code}" },
                        errorMessage = parsed.errorMessage.takeUnless { it == "DSH 未返回原因。" }.orEmpty()
                            .ifBlank { "无法读取上下文占用（HTTP ${response.code}）。" },
                    )
                }
            }
        } catch (_: Throwable) {
            DshContextStatus(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接，请稍后重试。")
        }
    }

    /**
     * R159: ask DSH to compact older history into a summary now. This is a user-confirmed,
     * model-backed maintenance call and may take minutes; the bridge bounds it at 10 minutes.
     */
    internal fun compactContext(config: AppConfig, sessionId: String): DshCompactResponse {
        if (config.testMode) {
            return DshCompactResponse(ok = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH，无法压缩上下文。")
        }
        if (sessionId.isBlank()) {
            return DshCompactResponse(ok = false, errorCode = "no_session", errorMessage = "当前会话尚未建立。")
        }
        return try {
            val payload = JSONObject().put("sessionId", sessionId.trim())
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/compact")
                .header("Authorization", "Bearer ${config.apiKey}")
                .post(payload.toString().toByteArray(Charsets.UTF_8).toRequestBody(JSON_MEDIA))
                .build()
            compactionClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    DshContextJson.parseCompact(body)
                } else {
                    DshContextJson.errorResponse(body, "http_${response.code}", "压缩上下文失败（HTTP ${response.code}）。")
                }
            }
        } catch (_: Throwable) {
            DshCompactResponse(ok = false, errorCode = "network", errorMessage = "与 DSH 桥接的连接中断，压缩结果未知；请刷新上下文状态后再决定是否重试。")
        }
    }

    /** R160: read the live session's effective DSH permission preset and process catalog. */
    internal fun fetchPermissionState(config: AppConfig, sessionId: String): DshPermissionState {
        if (config.testMode) {
            return DshPermissionState(ok = false, available = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH，无法读取权限预设。")
        }
        if (sessionId.isBlank()) {
            return DshPermissionState(ok = false, live = false, errorCode = "no_session", errorMessage = "当前会话尚未建立。")
        }
        return try {
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/permissions?sessionId=" + java.net.URLEncoder.encode(sessionId.trim(), "UTF-8"))
                .header("Authorization", "Bearer ${config.apiKey}")
                .get()
                .build()
            controlClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    DshPermissionJson.parse(body)
                } else {
                    DshPermissionJson.errorResponse(body, "http_${response.code}", "无法读取 DSH 权限预设（HTTP ${response.code}）。")
                }
            }
        } catch (_: Throwable) {
            DshPermissionState(ok = false, available = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接，请稍后重试。")
        }
    }

    /**
     * R160: ask DSH to apply a preset to the exact live session. DSH updates the sandbox and
     * approval knobs synchronously; the response is re-read from the host and may carry actual
     * state even when the switch reported an error.
     */
    internal fun switchPermissionPreset(config: AppConfig, sessionId: String, preset: String): DshPermissionState {
        if (config.testMode) {
            return DshPermissionState(ok = false, available = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH，无法切换权限预设。")
        }
        if (sessionId.isBlank()) {
            return DshPermissionState(ok = false, live = false, errorCode = "no_session", errorMessage = "当前会话尚未建立。")
        }
        if (preset.isBlank()) {
            return DshPermissionState(ok = false, errorCode = "invalid_preset", errorMessage = "请选择有效的权限预设。")
        }
        return try {
            val payload = JSONObject().put("sessionId", sessionId.trim()).put("preset", preset.trim())
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/permission")
                .header("Authorization", "Bearer ${config.apiKey}")
                .post(payload.toString().toByteArray(Charsets.UTF_8).toRequestBody(JSON_MEDIA))
                .build()
            controlClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    DshPermissionJson.parse(body)
                } else {
                    DshPermissionJson.errorResponse(body, "http_${response.code}", "切换权限预设失败（HTTP ${response.code}）。")
                }
            }
        } catch (_: Throwable) {
            DshPermissionState(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接，权限切换结果未确认；请稍后刷新权限状态。")
        }
    }

    /**
     * R165/R166: read-only host transcript for the bound workspace session. The bridge returns only
     * sanitized user/assistant text (pages of at most 40 messages, each ≤4000 chars); this client never
     * requests logs, reasoning, tool arguments/results or any mutation. Text is shown on-device
     * only and is not logged or persisted by this method.
     */
    internal fun fetchHostTranscript(
        config: AppConfig,
        sessionId: String,
        before: Int? = null,
        limit: Int? = null,
        role: String = "",
    ): HostTranscript {
        if (config.testMode) {
            return HostTranscript(ok = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH，无法读取主机会话记录。")
        }
        if (sessionId.isBlank()) {
            return HostTranscript(ok = false, errorCode = "no_session", errorMessage = "当前会话尚未建立。")
        }
        return try {
            val encoded = java.net.URLEncoder.encode(sessionId.trim(), "UTF-8")
            val query = buildList {
                if (before != null) add("before=${before.coerceAtLeast(0)}")
                if (limit != null) add("limit=${limit.coerceIn(1, 40)}")
                if (role == "user" || role == "assistant") add("role=$role")
            }.joinToString("&")
            val suffix = if (query.isEmpty()) "" else "?$query"
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/sessions/$encoded/messages$suffix")
                .header("Authorization", "Bearer ${config.apiKey}")
                .get()
                .build()
            controlClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) HostTranscriptJson.parse(body)
                else HostTranscriptJson.errorResponse(body, "http_${response.code}", "无法读取主机会话记录（HTTP ${response.code}）。")
            }
        } catch (_: Throwable) {
            HostTranscript(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接，无法读取主机会话记录，请稍后重试。")
        }
    }

    /** R161: list recent raw image objects in the host DSH attachment library (metadata only). */
    internal fun fetchHostAttachments(config: AppConfig, limit: Int = 10, offset: Int = 0): HostAttachmentListResponse {
        if (config.testMode) {
            return HostAttachmentListResponse(ok = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH，无法读取主机附件。")
        }
        val safeLimit = limit.coerceIn(1, 50)
        val safeOffset = offset.coerceAtLeast(0)
        return try {
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/attachments?limit=$safeLimit&offset=$safeOffset")
                .header("Authorization", "Bearer ${config.apiKey}")
                .get()
                .build()
            controlClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    DshAttachmentJson.parseList(body)
                } else {
                    DshAttachmentJson.errorResponse(body, "http_${response.code}", "无法读取主机附件列表（HTTP ${response.code}）。")
                }
            }
        } catch (_: Throwable) {
            HostAttachmentListResponse(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接，请稍后重试。")
        }
    }

    /**
     * R161: download one content-addressed host image object. The F300 verifies SHA-256 equals
     * the requested id and enforces a 32 MiB cap before any caller may write it to local storage.
     * Only explicit user taps call this; listing/downloading never deletes or executes host data.
     */
    internal fun downloadHostAttachment(config: AppConfig, id: String): HostAttachmentDownload {
        if (config.testMode) {
            return HostAttachmentDownload(ok = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH，无法下载主机附件。")
        }
        if (!DshAttachmentFormat.isValidId(id)) {
            return HostAttachmentDownload(ok = false, errorCode = "invalid_attachment_id", errorMessage = "附件标识格式无效。")
        }
        return try {
            val request = Request.Builder()
                .url(bridgeRoot(config.baseUrl) + "/shengtan/attachments/$id")
                .header("Authorization", "Bearer ${config.apiKey}")
                .get()
                .build()
            controlClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val body = response.body?.string().orEmpty()
                    val (code, message) = DshAttachmentJson.errorCodeFromBody(body)
                    return HostAttachmentDownload(
                        ok = false,
                        errorCode = code.ifBlank { "http_${response.code}" },
                        errorMessage = message.ifBlank { "下载主机附件失败（HTTP ${response.code}）。" },
                    )
                }
                val body = response.body ?: return HostAttachmentDownload(ok = false, errorCode = "empty_body", errorMessage = "主机附件响应为空。")
                val declared = body.contentLength()
                if (declared > MAX_ATTACHMENT_BYTES) {
                    return HostAttachmentDownload(ok = false, errorCode = "attachment_too_large", errorMessage = "附件超过 32 MB 安全上限，未下载。")
                }
                val bytes = body.bytes()
                if (bytes.isEmpty()) return HostAttachmentDownload(ok = false, errorCode = "empty_attachment", errorMessage = "附件内容为空，未保存。")
                if (bytes.size > MAX_ATTACHMENT_BYTES) {
                    return HostAttachmentDownload(ok = false, errorCode = "attachment_too_large", errorMessage = "附件超过 32 MB 安全上限，未保存。")
                }
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                val hex = digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
                if (hex != id) {
                    return HostAttachmentDownload(ok = false, errorCode = "integrity_error", errorMessage = "附件副本校验失败（内容摘要不一致），未保存。")
                }
                val mediaType = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
                    ?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
                HostAttachmentDownload(ok = true, bytes = bytes, mediaType = mediaType)
            }
        } catch (_: Throwable) {
            HostAttachmentDownload(ok = false, errorCode = "network", errorMessage = "下载主机附件失败，请检查连接后重试。")
        }
    }

    /** R172: list pending tool approvals for the bound session from the official gateway relay. */
    internal fun fetchPendingApprovals(config: AppConfig, sessionId: String): DshApprovalList {
        if (config.testMode) return DshApprovalList(ok = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH。")
        if (sessionId.isBlank()) return DshApprovalList(ok = false, errorCode = "no_session", errorMessage = "当前会话尚未建立。")
        return try {
            val sid = java.net.URLEncoder.encode(sessionId.trim(), "UTF-8")
            val request = Request.Builder().url(bridgeRoot(config.baseUrl) + "/shengtan/approvals?sessionId=$sid")
                .header("Authorization", "Bearer ${config.apiKey}").get().build()
            approvalClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) DshApprovalJson.parseList(body)
                else DshApprovalJson.errorList(body, "http_${response.code}", "无法读取待处理审批（HTTP ${response.code}）。")
            }
        } catch (_: Throwable) {
            DshApprovalList(ok = false, errorCode = "network", errorMessage = "无法连接 DSH 桥接读取审批待办。")
        }
    }

    /** R172: submit exactly one decision for one gateway eventId; uncertain results are not retried. */
    internal fun respondToApproval(config: AppConfig, sessionId: String, eventId: String, decision: String): DshApprovalDecisionResult {
        if (config.testMode) return DshApprovalDecisionResult(ok = false, errorCode = "test_mode", errorMessage = "本机测试模式不连接 DSH。")
        if (sessionId.isBlank() || eventId.isBlank()) return DshApprovalDecisionResult(ok = false, errorCode = "invalid_approval", errorMessage = "审批待办标识无效。")
        if (decision != "allowed-once" && decision != "rejected") return DshApprovalDecisionResult(ok = false, errorCode = "invalid_approval_decision", errorMessage = "审批决定无效。")
        return try {
            val payload = JSONObject().put("sessionId", sessionId.trim()).put("eventId", eventId).put("decision", decision)
            val request = Request.Builder().url(bridgeRoot(config.baseUrl) + "/shengtan/approval")
                .header("Authorization", "Bearer ${config.apiKey}")
                .post(payload.toString().toByteArray(Charsets.UTF_8).toRequestBody(JSON_MEDIA)).build()
            approvalClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) DshApprovalJson.parseDecision(body)
                else DshApprovalJson.errorDecision(body, "http_${response.code}", "审批提交未被主机接受（HTTP ${response.code}）。")
            }
        } catch (_: Throwable) {
            DshApprovalDecisionResult(ok = false, errorCode = "network_unconfirmed", errorMessage = "审批提交结果未确认，未自动重试；请刷新状态并以桌面/DSH会话为准。")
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
        private const val COMPACTION_TIMEOUT_SECONDS = 610L
        private const val MAX_ATTACHMENT_BYTES = 32 * 1024 * 1024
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
