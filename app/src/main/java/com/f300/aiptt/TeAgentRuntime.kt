package com.f300.aiptt

import android.content.Context
import android.os.SystemClock

/**
 * Coordinator between the native Agent pages, AgentRegistry and EmbeddedFrp.
 * F300 never asks the user to type frp settings: a scanned invite updates both registry and frpc.
 */
internal class TeAgentRuntime(context: Context) {
    private val app = context.applicationContext
    private val vault = AgentVault(app)
    val registry: AgentRegistry = vault.load()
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
        return try {
            vault.save(registry)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun stop() {
        try { vault.save(registry) } catch (_: Throwable) {}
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
        vault.save(registry)
        val settings = registry.tunnelSettings()
        if (settings == null) frp.stop() else frp.reload(settings, registry.visitors())
    }

    /** Waits for frpc login and then for the DSH bridge to answer /health through the tunnel. */
    fun awaitReady(timeoutMs: Long = 8_000): Boolean {
        val agent = registry.current() ?: return false
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        if (!frp.awaitLogin(minOf(5_000, timeoutMs))) return false
        while (SystemClock.elapsedRealtime() < deadline) {
            if (AgentHealthProbe.check(agent.bindPort, 800)) return true
            Thread.sleep(250)
        }
        return false
    }

    companion object {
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
