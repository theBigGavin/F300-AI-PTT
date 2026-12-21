package com.f300.aiptt

import android.content.Context
import android.os.SystemClock

/**
 * Coordinator between the native Agent pages, AgentRegistry and EmbeddedFrp.
 * F300 never asks the user to type frp settings: a scanned invite updates both registry and frpc.
 */
internal class TeAgentRuntime(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("agents", Context.MODE_PRIVATE)
    val registry: AgentRegistry = AgentRegistry.fromJson(prefs.getString(KEY_STATE, null))
    val frp = EmbeddedFrp(app)

    fun current(): AgentRecord? = registry.current()
    fun list(): List<AgentRecord> = registry.list()

    /** Decode, validate expiry, persist and reconfigure the embedded visitor process. */
    fun bindQr(raw: String, nowSeconds: Long = System.currentTimeMillis() / 1000): AgentRecord {
        val invite = AgentInviteCodec.decode(raw, nowSeconds)
        val record = registry.bind(invite)
        // A freshly paired Agent becomes the active channel for the next request.
        registry.select(record.agentId)
        persistAndReload()
        return record
    }

    fun select(agentId: String): Boolean {
        if (!registry.select(agentId)) return false
        persistAndReload()
        return true
    }

    fun unbind(agentId: String): Boolean {
        if (!registry.unbind(agentId)) return false
        persistAndReload()
        return true
    }

    fun rename(agentId: String, newName: String): Boolean {
        if (!registry.rename(agentId, newName)) return false
        prefs.edit().putString(KEY_STATE, registry.toJson()).commit()
        return true
    }

    fun stop() {
        prefs.edit().putString(KEY_STATE, registry.toJson()).apply()
        frp.stop()
    }

    fun frpState(): EmbeddedFrp.FrpState = frp.state()

    /** Resumes the persisted visitor configuration after a process/Activity restart. */
    fun restoreTunnel() {
        val settings = registry.tunnelSettings()
        if (settings == null) {
            // Also clears a stale frpc.toml left by an older build after the last Agent was unbound.
            frp.stop()
            return
        }
        frp.reload(settings, registry.visitors())
    }

    private fun persistAndReload() {
        prefs.edit().putString(KEY_STATE, registry.toJson()).commit()
        val settings = registry.tunnelSettings()
        if (settings == null) frp.stop() else frp.reload(settings, registry.visitors())
    }

    /** Waits for frpc login and checks the selected Agent's local visitor port. */
    fun awaitReady(timeoutMs: Long = 8_000): Boolean {
        val agent = registry.current() ?: return false
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        if (!frp.awaitLogin(minOf(5_000, timeoutMs))) return false
        while (SystemClock.elapsedRealtime() < deadline) {
            if (frp.probeLocalPort(agent.bindPort, 800)) return true
            Thread.sleep(250)
        }
        return false
    }

    companion object {
        private const val KEY_STATE = "state_json"
        @Volatile private var instance: TeAgentRuntime? = null

        /** One frpc supervisor per app process; every TE page shares the same selected Agent. */
        fun shared(context: Context): TeAgentRuntime = instance ?: synchronized(this) {
            instance ?: TeAgentRuntime(context.applicationContext).also {
                instance = it
                it.restoreTunnel()
            }
        }
    }
}
