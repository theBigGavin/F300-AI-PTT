package com.f300.aiptt

import java.net.HttpURLConnection
import java.net.URL

/**
 * Optional remote reporting of the audit anchor. When `config.json` contains a non-blank
 * `auditAnchorUrl`, the app POSTs the same JSON that it exports to `audit-anchor.json` after a
 * successful/failed verification on app start/resume (see MainActivity.exportAuditAnchor).
 *
 * Policy: HTTPS only, except explicit loopback HTTP test URLs (same rule as the update manifest).
 * The anchor contains no secrets (only chain head/sequence/counts/timestamps and a Chinese status
 * reason); transport security is still required so an off-device ledger/alerting service can trust
 * what it receives. Reporting is best-effort: failures never affect the UI or the local export.
 */
internal object AuditAnchorReporter {
    const val HEADER_DEVICE = "X-F300-Audit-Anchor"
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val READ_TIMEOUT_MS = 5_000

    /** Returns null when the URL is blank (reporting disabled) or acceptable; otherwise a policy error. */
    fun urlError(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        return if (UpdateSigning.isSecureHttpUrl(trimmed)) null else "审计锚点上报地址必须使用 HTTPS（本机回环测试可用 HTTP）"
    }

    fun isEnabled(url: String): Boolean = url.trim().isNotEmpty() && urlError(url) == null

    /**
     * Blocking POST of [json] to [url]. Must be called off the main thread. Returns true only for
     * a 2xx response. Never throws; connection/read timeouts are bounded.
     */
    fun post(url: String, json: String, token: String = ""): Boolean {
        if (!isEnabled(url)) return false
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url.trim()).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "F300-AuditAnchor/1")
                setRequestProperty(HEADER_DEVICE, "f300-audit-anchor/1")
                // Optional shared secret for the management endpoint. Sent only in the request
                // header over HTTPS (or loopback in tests); never included in the anchor JSON/body.
                val bearer = token.trim()
                if (bearer.isNotEmpty()) setRequestProperty("Authorization", "Bearer $bearer")
            }
            connection.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            connection.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            connection?.disconnect()
        }
    }
}
