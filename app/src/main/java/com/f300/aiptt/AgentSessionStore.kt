package com.f300.aiptt

import android.content.Context

/**
 * Per-Agent sticky DSH session/workspace selection (private SharedPreferences, not secrets).
 * Recording the bridge's X-DSH-Session-Id lets the next turn resume the same DSH conversation;
 * "new chat" or an explicit workspace/session switch clears or replaces it.
 */
class AgentSessionStore(
    context: Context,
    prefsName: String = "agent_session",
) {
    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    fun sessionId(agentId: String): String = prefs.getString("session:$agentId", "").orEmpty()

    fun workspaceId(agentId: String): String = prefs.getString("workspace:$agentId", "").orEmpty()

    fun saveSession(agentId: String, sessionId: String) {
        if (agentId.isBlank() || sessionId.isBlank()) return
        prefs.edit().putString("session:$agentId", sessionId.trim()).apply()
    }

    fun saveWorkspace(agentId: String, workspaceId: String) {
        if (agentId.isBlank()) return
        if (workspaceId.isBlank()) {
            prefs.edit().remove("workspace:$agentId").apply()
        } else {
            prefs.edit().putString("workspace:$agentId", workspaceId.trim()).apply()
        }
    }

    /** Starts a new DSH conversation for this Agent on its next voice turn; workspace stays. */
    fun clearSession(agentId: String) {
        if (agentId.isBlank()) return
        prefs.edit().remove("session:$agentId").apply()
    }

    /** Drops both session and workspace selection (e.g. when the Agent is unbound). */
    fun clearAgent(agentId: String) {
        if (agentId.isBlank()) return
        prefs.edit().remove("session:$agentId").remove("workspace:$agentId").apply()
    }

    /** Marks that the Workspace/Session screen replaced or cleared the local conversation. */
    fun requestConversationReload() {
        prefs.edit().putBoolean(KEY_RELOAD, true).apply()
    }

    /** Consumed by MainActivity.onResume to refresh the thread from the updated store. */
    fun consumeConversationReload(): Boolean {
        if (!prefs.getBoolean(KEY_RELOAD, false)) return false
        prefs.edit().putBoolean(KEY_RELOAD, false).apply()
        return true
    }

    private companion object {
        const val KEY_RELOAD = "reload_conversation"
    }
}
