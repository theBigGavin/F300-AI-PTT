package com.f300.aiptt

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

internal data class DshWorkspace(val id: String, val title: String, val path: String, val sessionCount: Int, val isDefault: Boolean)
internal data class DshWorkspaceList(val defaultTitle: String, val defaultPath: String, val workspaces: List<DshWorkspace>)
internal data class DshSession(val id: String, val title: String, val updatedAt: Long, val createdAt: Long, val cwd: String)
internal data class DshTranscript(val sessionId: String, val title: String, val messages: List<ChatMessage>, val truncated: Boolean)

/**
 * Small host-side workspace/session API client for the Workspace & Sessions screen. It talks to
 * the bound DSH bridge through the same local frp visitor port and per-device Bearer token as chat.
 */
internal class DshWorkspaceClient(
    connectTimeoutSeconds: Long = 5,
    readTimeoutSeconds: Long = 12,
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build()

    fun listWorkspaces(agent: AgentRecord): DshWorkspaceList {
        val root = get(agent, "/shengtan/workspaces")
        val default = root.optJSONObject("default")
        val array = root.optJSONArray("workspaces") ?: throw IOException("工作区列表响应缺少 workspaces")
        val workspaces = ArrayList<DshWorkspace>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            workspaces.add(
                DshWorkspace(
                    id = item.optString("id"),
                    title = item.optString("title"),
                    path = item.optString("path"),
                    sessionCount = item.optInt("sessionCount", 0),
                    isDefault = item.optBoolean("isDefault", false),
                ),
            )
        }
        return DshWorkspaceList(
            defaultTitle = default?.optString("title").orEmpty(),
            defaultPath = default?.optString("path").orEmpty(),
            workspaces = workspaces.filter { it.id.isNotBlank() },
        )
    }

    fun createWorkspace(agent: AgentRecord, path: String, title: String): DshWorkspace {
        val body = JSONObject().put("path", path).put("title", title).toString()
        val root = post(agent, "/shengtan/workspaces", body)
        val item = root.optJSONObject("workspace") ?: throw IOException("新建工作区响应缺少 workspace")
        return DshWorkspace(
            id = item.optString("id"),
            title = item.optString("title"),
            path = item.optString("path"),
            sessionCount = item.optInt("sessionCount", 0),
            isDefault = item.optBoolean("isDefault", false),
        )
    }

    fun listSessions(agent: AgentRecord, workspaceId: String): List<DshSession> {
        val query = if (workspaceId.isBlank()) "" else "?workspaceId=" + URLEncoder.encode(workspaceId, "UTF-8")
        val root = get(agent, "/shengtan/sessions$query")
        val array = root.optJSONArray("sessions") ?: return emptyList()
        val sessions = ArrayList<DshSession>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("id")
            if (id.isBlank()) continue
            sessions.add(
                DshSession(
                    id = id,
                    title = item.optString("title").ifBlank { "会话 ${id.take(16)}" },
                    updatedAt = item.optLong("updatedAt", 0L),
                    createdAt = item.optLong("createdAt", 0L),
                    cwd = item.optString("cwd"),
                ),
            )
        }
        return sessions
    }

    fun fetchTranscript(agent: AgentRecord, sessionId: String): DshTranscript {
        val safe = URLEncoder.encode(sessionId, "UTF-8")
        val root = get(agent, "/shengtan/sessions/$safe/messages")
        val array = root.optJSONArray("messages") ?: throw IOException("会话记录响应缺少 messages")
        val messages = ArrayList<ChatMessage>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val role = item.optString("role")
            val text = item.optString("text")
            if ((role == "user" || role == "assistant") && text.isNotBlank()) messages.add(ChatMessage(role, text, item.optLong("time", 0L)))
        }
        // The local conversation view is capped at the newest 20 messages.
        return DshTranscript(
            sessionId = root.optString("sessionId", sessionId),
            title = root.optString("title"),
            messages = messages.takeLast(20),
            truncated = root.optBoolean("truncated", false) || messages.size > 20,
        )
    }

    private fun get(agent: AgentRecord, path: String): JSONObject =
        execute(Request.Builder().url(endpoint(agent, path)).get().build(), agent)

    private fun post(agent: AgentRecord, path: String, body: String): JSONObject =
        execute(
            Request.Builder().url(endpoint(agent, path))
                .post(body.toByteArray(Charsets.UTF_8).toRequestBody(JSON_MEDIA)).build(),
            agent,
        )

    private fun execute(request: Request, agent: AgentRecord): JSONObject {
        val authorized = request.newBuilder()
            .header("Authorization", "Bearer ${agent.apiToken}")
            .header("Accept", "application/json")
            // The local frp visitor tunnel may drop pooled keep-alive connections between requests;
            // one fresh connection per UI API call avoids stale-socket EOF ("unexpected end of
            // stream") while listing workspaces/sessions and then loading a transcript.
            .header("Connection", "close")
            .build()
        client.newCall(authorized).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = try {
                    JSONObject(text).optJSONObject("error")?.optString("message").orEmpty()
                } catch (_: Exception) { "" }
                throw IOException("HTTP ${response.code}${if (detail.isBlank()) "" else "：$detail"}")
            }
            return try {
                JSONObject(text)
            } catch (_: Exception) {
                throw IOException("工作区/会话接口返回了无效 JSON")
            }
        }
    }

    private fun endpoint(agent: AgentRecord, path: String): String = "http://127.0.0.1:${agent.bindPort}$path"

    private companion object {
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
