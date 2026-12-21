package com.f300.aiptt

import java.net.HttpURLConnection
import java.net.URL

/**
 * End-to-end health of the Agent tunnel: the local visitor port is only "online" when the DSH
 * bridge on the other end answers GET /health with status ok and a non-empty version. A plain TCP
 * connect can succeed while frps/host frpc/bridge are down, so UI and binding readiness use this.
 */
internal object AgentHealthProbe {
    private val STATUS_OK = Regex("\"status\"\\s*:\\s*\"ok\"")
    private val VERSION = Regex("\"version\"\\s*:\\s*\"([^\"]+)\"")

    fun isHealthy(code: Int, body: String): Boolean =
        code == 200 && STATUS_OK.containsMatchIn(body) && VERSION.containsMatchIn(body)

    fun check(port: Int, timeoutMs: Int = 800): Boolean {
        if (port !in 1..65535) return false
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("http://127.0.0.1:$port/health").openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                requestMethod = "GET"
                useCaches = false
                setRequestProperty("Accept", "application/json")
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                val buffer = CharArray(4096)
                val count = reader.read(buffer)
                if (count > 0) String(buffer, 0, count) else ""
            }.orEmpty()
            isHealthy(code, body)
        } catch (_: Throwable) {
            false
        } finally {
            try { connection?.disconnect() } catch (_: Throwable) {}
        }
    }
}
