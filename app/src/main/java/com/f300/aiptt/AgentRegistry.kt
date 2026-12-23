package com.f300.aiptt

import org.json.JSONArray
import org.json.JSONObject

internal data class AgentRecord(
    val agentId: String,
    val name: String,
    val frpsAddr: String,
    val frpsPort: Int,
    val frpsToken: String,
    val serverName: String,
    val secretKey: String,
    val bindPort: Int,
    val fingerprint: String,
    val apiBasePath: String = "/v1",
    val defaultModel: String = "",
    val apiToken: String = "",
    /** Optional FRP TLS pinning carried from the invite; empty = legacy unpinned TLS. */
    val frpTlsCaPem: String = "",
    val frpTlsServerName: String = "",
) {
    val apiBaseUrl: String get() = "http://127.0.0.1:$bindPort${apiBasePath.trimEnd('/')}"
    fun boundFrp(): BoundFrpAgent = BoundFrpAgent(agentId, bindPort, serverName, secretKey)
    fun frpSettings(): FrpClientSettings = FrpClientSettings(
        frpsAddr, frpsPort, frpsToken,
        trustedCaPem = frpTlsCaPem, tlsServerName = frpTlsServerName,
    )
}

/** In-memory authority for bound Agents. Persistence must encrypt/save its toJson output privately. */
internal class AgentRegistry {
    private val agents = LinkedHashMap<String, AgentRecord>()
    var currentId: String? = null
        private set

    fun list(): List<AgentRecord> = agents.values.toList()
    fun current(): AgentRecord? = currentId?.let { agents[it] } ?: agents.values.firstOrNull()
    fun get(id: String): AgentRecord? = agents[id]
    fun isBound(id: String): Boolean = id in agents
    fun isEmpty(): Boolean = agents.isEmpty()

    /** Adds or replaces by stable agentId. First bound Agent becomes current automatically. */
    fun bind(invite: AgentInvite): AgentRecord {
        val record = AgentRecord(
            agentId = invite.agentId, name = invite.name, frpsAddr = invite.frpsAddr, frpsPort = invite.frpsPort,
            frpsToken = invite.frpsToken, serverName = invite.serverName, secretKey = invite.secretKey,
            bindPort = invite.bindPort, fingerprint = invite.fingerprint, apiBasePath = invite.apiBasePath,
            apiToken = invite.apiToken,
            frpTlsCaPem = invite.frpTlsCaPem, frpTlsServerName = invite.frpTlsServerName,
        )
        agents[record.agentId] = record
        if (currentId == null) currentId = record.agentId
        return record
    }

    fun select(agentId: String): Boolean {
        if (agentId !in agents) return false
        currentId = agentId
        return true
    }

    /** Display names are user-facing only; agentId and tunnel secrets stay stable. */
    fun rename(agentId: String, newName: String): Boolean {
        val record = agents[agentId] ?: return false
        val name = newName.trim()
        if (name.isEmpty() || name.length > 40) return false
        agents[agentId] = record.copy(name = name)
        return true
    }

    /** Removes Agent and its visitor; if it was current, falls back to the first remaining Agent. */
    fun unbind(agentId: String): Boolean {
        if (agents.remove(agentId) == null) return false
        if (currentId == agentId) currentId = agents.keys.firstOrNull()
        return true
    }

    /** frpc settings follow the current Agent's invite in this design; all Agents share one frps. */
    fun tunnelSettings(): FrpClientSettings? = current()?.frpSettings()
    fun visitors(): List<BoundFrpAgent> = agents.values.map { it.boundFrp() }

    fun toJson(): String {
        val array = JSONArray()
        for (a in agents.values) {
            array.put(JSONObject()
                .put("agentId", a.agentId).put("name", a.name).put("frpsAddr", a.frpsAddr).put("frpsPort", a.frpsPort)
                .put("frpsToken", a.frpsToken).put("serverName", a.serverName).put("secretKey", a.secretKey)
                .put("bindPort", a.bindPort).put("fingerprint", a.fingerprint).put("apiBasePath", a.apiBasePath)
                .put("defaultModel", a.defaultModel).put("apiToken", a.apiToken)
                .put("frpTlsCa", a.frpTlsCaPem).put("frpTlsServerName", a.frpTlsServerName))
        }
        return JSONObject().put("version", 1).put("currentId", currentId ?: JSONObject.NULL).put("agents", array).toString()
    }

    companion object {
        fun fromJson(raw: String?): AgentRegistry {
            val registry = AgentRegistry()
            if (raw.isNullOrBlank()) return registry
            try {
                val root = JSONObject(raw)
                val array = root.optJSONArray("agents") ?: return registry
                for (i in 0 until array.length()) {
                    val a = array.optJSONObject(i) ?: continue
                    val id = a.optString("agentId"); val port = a.optInt("bindPort")
                    if (id.isBlank() || port !in 1024..65535 || a.optString("secretKey").length < 16) continue
                    // Fail closed on corrupted pinning metadata: keep the Agent but drop an invalid
                    // CA/serverName pair instead of emitting an unusable or unsafe frpc config.
                    val storedCa = FrpTlsPin.normalizeCaPem(a.optString("frpTlsCa"))
                    val storedName = a.optString("frpTlsServerName").trim()
                    val pinned = FrpTlsPin.isValidCaPem(storedCa) && FrpTlsPin.isValidServerName(storedName)
                    registry.agents[id] = AgentRecord(
                        id, a.optString("name").ifBlank { id }, a.optString("frpsAddr"), a.optInt("frpsPort"),
                        a.optString("frpsToken"), a.optString("serverName"), a.optString("secretKey"), port,
                        a.optString("fingerprint"), a.optString("apiBasePath").ifBlank { "/v1" }, a.optString("defaultModel"),
                        a.optString("apiToken"),
                        if (pinned) storedCa else "", if (pinned) storedName else "",
                    )
                }
                registry.currentId = root.optString("currentId").takeIf { it in registry.agents }
                if (registry.currentId == null) registry.currentId = registry.agents.keys.firstOrNull()
            } catch (_: Throwable) { return AgentRegistry() }
            return registry
        }
    }
}
