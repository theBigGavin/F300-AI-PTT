package com.f300.aiptt

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * frpc is bundled inside ShengTan (assets/frp/frpc-arm), extracted to app-private storage and
 * supervised here. It is a visitor-only client: the app never exposes an inbound proxy.
 */
internal class EmbeddedFrp(private val context: Context) {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "f300-frp-control").apply { isDaemon = true } }
    private val state = AtomicReference(FrpState())
    @Volatile private var process: Process? = null
    @Volatile private var stopping = false

    data class FrpState(
        val phase: String = "STOPPED",
        val detail: String = "",
        val pid: Long = -1,
        val logTail: List<String> = emptyList(),
    )

    fun state(): FrpState = state.get()
    /** Process.isAlive() is Java 8 API 26+ on Android; exitValue() works on the API 24 target. */
    fun isRunning(): Boolean = process?.let { running ->
        try { running.exitValue(); false } catch (_: IllegalThreadStateException) { true } catch (_: Throwable) { false }
    } == true

    fun start(settings: FrpClientSettings, agents: List<BoundFrpAgent>) {
        executor.execute {
            try {
                stopInternal()
                state.set(FrpState("STARTING", "准备内置 frpc"))
                val dir = File(context.noBackupFilesDir, "frp").apply { mkdirs() }
                val binary = File(dir, "frpc")
                installBinary(binary)
                val config = File(dir, "frpc.toml")
                config.writeText(FrpConfigBuilder.build(settings, agents), Charsets.UTF_8)
                config.setReadable(false, false)
                config.setReadable(true, true)
                config.setWritable(false, false)
                config.setWritable(true, true)
                stopping = false
                val started = ProcessBuilder(binary.absolutePath, "-c", config.absolutePath)
                    .directory(dir)
                    .redirectErrorStream(true)
                    .start()
                process = started
                state.set(FrpState("STARTING", "连接 frps · ${agents.size} 个 visitor", pid = pidOf(started)))
                Thread({ readLogs(started) }, "f300-frpc-log").apply { isDaemon = true }.start()
            } catch (error: Throwable) {
                deleteConfig()
                state.set(FrpState("ERROR", "内置 frpc 启动失败：${error.message ?: error.javaClass.simpleName}"))
            }
        }
    }

    /** Rewrites the same private config and safely replaces the process. */
    fun reload(settings: FrpClientSettings, agents: List<BoundFrpAgent>) = start(settings, agents)

    fun stop() {
        stopping = true
        executor.execute { stopInternal() }
    }

    /** Waits until login succeeds (or the process exits). Call from a background thread. */
    fun awaitLogin(timeoutMs: Long = 8_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val s = state.get()
            if (s.phase == "RUNNING") return true
            if (s.phase == "ERROR" || s.phase == "STOPPED") return false
            Thread.sleep(100)
        }
        return false
    }

    /** Optional end-to-end check: a successful local TCP connect proves the visitor path opens. */
    fun probeLocalPort(port: Int, timeoutMs: Int = 2_500): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), timeoutMs); true }
    } catch (_: Throwable) { false }

    private fun installBinary(target: File) {
        val expected = SHA256_FRPC_ARM
        if (target.isFile && target.length() == FRPC_SIZE && sha256(target) == expected && target.canExecute()) return
        val temp = File(target.parentFile, "frpc.tmp")
        context.assets.open("frp/frpc-arm").use { input -> temp.outputStream().use { output -> input.copyTo(output) } }
        if (sha256(temp) != expected) { temp.delete(); throw IllegalStateException("内置 frpc 校验失败") }
        if (target.exists()) target.delete()
        if (!temp.renameTo(target)) { temp.copyTo(target, overwrite = true); temp.delete() }
        target.setExecutable(true, true)
    }

    private fun readLogs(started: Process) {
        val tail = ArrayDeque<String>()
        try {
            started.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { raw ->
                    val line = redact(raw)
                    synchronized(tail) {
                        tail.addLast(line)
                        while (tail.size > 24) tail.removeFirst()
                    }
                    val phase = when {
                        line.contains("login to server success") -> "RUNNING"
                        line.contains("[E]") || line.contains("[W]") && line.contains("login") -> state.get().phase
                        else -> state.get().phase
                    }
                    val current = state.get()
                    state.set(current.copy(phase = phase, detail = when (phase) { "RUNNING" -> "已连接 frps"; else -> current.detail }, logTail = synchronized(tail) { tail.toList() }))
                }
            }
            val code = started.waitFor()
            if (!stopping && process === started) state.set(state.get().copy(phase = "ERROR", detail = "frpc 已退出（code=$code）"))
        } catch (error: Throwable) {
            if (!stopping) state.set(state.get().copy(phase = "ERROR", detail = "读取 frpc 日志失败：${error.message}"))
        }
    }

    private fun stopInternal() {
        val current = process
        process = null
        if (current != null) {
            try { current.destroy() } catch (_: Throwable) {}
            val deadline = SystemClock.elapsedRealtime() + 1500
            while (SystemClock.elapsedRealtime() < deadline) {
                val exited = try { current.exitValue(); true } catch (_: IllegalThreadStateException) { false } catch (_: Throwable) { true }
                if (exited) break
                try { Thread.sleep(50) } catch (_: InterruptedException) { break }
            }
            val stillRunning = try { current.exitValue(); false } catch (_: IllegalThreadStateException) { true } catch (_: Throwable) { false }
            if (stillRunning) {
                // destroyForcibly is API 26+; reflect only when this legacy runtime exposes it.
                try { current.javaClass.getMethod("destroyForcibly").invoke(current) } catch (_: Throwable) {}
            }
        }
        // A stopped/unbound tunnel must not leave frps credentials or stcp secrets behind on disk.
        deleteConfig()
        if (stopping) state.set(FrpState("STOPPED", "已停止"))
    }

    private fun deleteConfig() {
        try { File(File(context.noBackupFilesDir, "frp"), "frpc.toml").delete() } catch (_: Throwable) {}
    }

    private fun sha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer); if (n <= 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02X".format(it) }
    }

    /** Process.pid() is not public on Android 7; read the runtime field when available. */
    private fun pidOf(started: Process): Long = try {
        val field = started.javaClass.getDeclaredField("pid").apply { isAccessible = true }
        (field.get(started) as Number).toLong()
    } catch (_: Throwable) { -1L }

    companion object {
        private const val TAG = "F300Frp"
        internal const val FRPC_SIZE = 15_794_338L
        private const val SHA256_FRPC_ARM = "2520ECAA6B6A476AFE37BF82837C4249651F35A6A4C22B9D9949897B4C1B1876"
        private val SECRET_LINE = Regex("(?i)(auth\\.token|secretKey|token|secret)\\s*[=:]\\s*.*")

        /** Never let frps credentials or stcp secrets reach logcat, UI or crash reports. */
        internal fun redact(line: String): String = line.replace(SECRET_LINE, "$1 = [redacted]")
    }
}
