package com.f300.aiptt

import android.content.Context
import android.util.Log
import java.util.concurrent.atomic.AtomicReference

/** In-process, display-only receiver for official turns originated elsewhere (e.g. desktop). */
internal object DshOfficialInbox {
    private val listener = AtomicReference<((DshOfficialVisibleTurn) -> Unit)?>(null)
    fun register(callback: (DshOfficialVisibleTurn) -> Unit) { listener.set(callback) }
    fun unregister(callback: (DshOfficialVisibleTurn) -> Unit) { listener.compareAndSet(callback, null) }
    fun deliver(turn: DshOfficialVisibleTurn) { listener.get()?.invoke(turn) }
}

/**
 * R196 foreground-resident, read-only official event observer. It never calls prompt, never
 * creates a session, never speaks, and delivers only newly appended source.kind=user inputs and
 * formal assistant replies. A snapshot is used as a baseline (or gap-fill after reconnect), not
 * replayed as a flood of old messages.
 */
internal class DshOfficialObserver(private val context: Context) {
    @Volatile private var running = false
    @Volatile private var restartRequested = false
    private var thread: Thread? = null
    private var activeClient: DshOfficialSessionClient? = null

    fun start() {
        if (running) { restartRequested = true; return }
        running = true
        thread = Thread({ loop() }, "DshOfficialObserver").also { it.isDaemon = true; it.start() }
    }

    fun refresh() { restartRequested = true; activeClient?.cancelActive() }

    fun stop() {
        running = false
        activeClient?.cancelActive()
        thread?.interrupt()
        thread = null
    }

    private fun loop() {
        var lastDeliveredSeq = -1L
        var lastSession = ""
        var backoffMs = 1200L
        while (running) {
            restartRequested = false
            val runtime = TeAgentRuntime.shared(context)
            val agent = runtime.current()
            val sid = agent?.let { AgentSessionStore(context).sessionId(it.agentId) }.orEmpty()
            if (agent == null || sid.isBlank()) { pause(2500L); continue }
            if (sid != lastSession) { lastDeliveredSeq = -1L; lastSession = sid }
            val cfg = AppConfig.load(context).forDshAgent(agent)
            val timeline = DshOfficialTimeline()
            var connected = false
            val client = DshOfficialSessionClient()
            activeClient = client
            client.events(cfg, sid, { snapshot, delta ->
                if (restartRequested) return@events
                if (snapshot != null) {
                    timeline.replaceFromSnapshot(snapshot)
                    if (lastDeliveredSeq < 0L) lastDeliveredSeq = timeline.cursor
                    else if (timeline.cursor > lastDeliveredSeq) {
                        timeline.visible().filter { it.seq > lastDeliveredSeq }.forEach(DshOfficialInbox::deliver)
                        lastDeliveredSeq = timeline.cursor
                    }
                    connected = true
                    backoffMs = 1200L
                } else if (delta != null && connected) {
                    for (turn in timeline.append(delta)) {
                        if (turn.seq > lastDeliveredSeq) {
                            lastDeliveredSeq = turn.seq
                            DshOfficialInbox.deliver(turn)
                        }
                    }
                }
            }, { error ->
                if (error != null) Log.w("F300OfficialSync", "official event subscription ended: ${error.message?.take(120)}")
            })
            activeClient = null
            if (!running) break
            if (!restartRequested) pause(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(15000L)
        }
    }

    private fun pause(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) { }
    }
}
