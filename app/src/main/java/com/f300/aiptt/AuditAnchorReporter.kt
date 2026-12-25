package com.f300.aiptt

import android.util.Log
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/**
 * Optional remote reporting of the audit anchor. When `config.json` contains a non-blank
 * `auditAnchorUrl`, the app POSTs the same JSON that it exports to `audit-anchor.json` after a
 * successful/failed verification on app start/resume (see MainActivity.exportAuditAnchor).
 *
 * Policy: HTTPS only, except explicit loopback HTTP test URLs (same rule as the update manifest).
 * The anchor contains no secrets (only chain head/sequence/counts/timestamps and a Chinese status
 * reason); transport security is still required so an off-device ledger/alerting service can trust
 * what it receives. Reporting is best-effort: failures never affect the UI or the local export.
 *
 * Trust (Round 126): by default the Android system trust store is used. The F300 runs Android 7.1
 * with a 2016-era root store that does not trust newer public roots (e.g. ISRG Root X2 / Root YE),
 * so operators can set `auditAnchorCaPem` to a PEM CA bundle (private CA or a compatible public
 * chain). When present, the connection trusts only that bundle; system CAs are not added and
 * hostname verification still applies. This is trust-anchor pinning, not certificate pinning of a
 * leaf. The PEM is kept only in private config.json and is never logged or exported.
 */
internal object AuditAnchorReporter {
    const val HEADER_DEVICE = "X-F300-Audit-Anchor"
    private const val TAG = "F300AuditAnchor"
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val READ_TIMEOUT_MS = 5_000
    private const val MAX_ATTEMPTS = 2
    private const val RETRY_DELAY_MS = 300L

    /** Returns null when the URL is blank (reporting disabled) or acceptable; otherwise a policy error. */
    fun urlError(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        return if (UpdateSigning.isSecureHttpUrl(trimmed)) null else "审计锚点上报地址必须使用 HTTPS（本机回环测试可用 HTTP）"
    }

    /** Returns null when the optional CA bundle is blank (system trust) or a valid PEM bundle. */
    fun caError(trustedCaPem: String): String? {
        val pem = FrpTlsPin.normalizeCaPem(trustedCaPem)
        if (pem.isEmpty()) return null
        return if (FrpTlsPin.isValidCaPem(pem)) null else "审计锚点上报 CA 证书无效（需 PEM CERTIFICATE 块）"
    }

    fun isEnabled(url: String): Boolean = url.trim().isNotEmpty() && urlError(url) == null

    /** Reporting is active only for an accepted URL and an accepted (or blank) pinned CA bundle. */
    fun isActive(url: String, trustedCaPem: String = ""): Boolean = isEnabled(url) && caError(trustedCaPem) == null

    /**
     * Builds an SSLContext that trusts exactly the certificates in [trustedCaPem] (no system roots).
     * Throws when the PEM cannot be parsed into at least one X.509 certificate.
     */
    private fun pinnedContext(trustedCaPem: String): SSLContext {
        val pem = FrpTlsPin.normalizeCaPem(trustedCaPem)
        val factory = CertificateFactory.getInstance("X.509")
        val certificates = factory.generateCertificates(ByteArrayInputStream(pem.toByteArray(Charsets.UTF_8))).toList()
        require(certificates.isNotEmpty()) { "no certificates in pinned CA bundle" }
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType())
        keyStore.load(null, null)
        certificates.forEachIndexed { index, certificate -> keyStore.setCertificateEntry("audit-ca-$index", certificate) }
        val trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keyStore) }.trustManagers
        return SSLContext.getInstance("TLS").apply { init(null, trustManagers, null) }
    }

    private fun hostOf(url: String): String = try {
        URL(url.trim()).host ?: "?"
    } catch (_: Exception) {
        "?"
    }

    private fun logInfo(message: String) {
        // android.util.Log is a no-op/stub in JVM unit tests; never let diagnostics affect reporting.
        try { Log.i(TAG, message) } catch (_: Throwable) {}
    }

    private fun logWarn(message: String) {
        try { Log.w(TAG, message) } catch (_: Throwable) {}
    }

    /**
     * Blocking POST of [json] to [url]. Must be called off the main thread. Returns true only for
     * a 2xx response. Never throws; connection/read timeouts are bounded.
     *
     * One retry (after [RETRY_DELAY_MS]) is attempted for transient failures: I/O errors, HTTP 5xx,
     * 408 and 429. Other 4xx responses (e.g. 401/403/404) are not retried so a misconfigured token
     * or endpoint does not hammer the server.
     *
     * [trustedCaPem] blank uses the system trust store; non-blank pins the trusted CA bundle for the
     * HTTPS connection (ignored for loopback HTTP).
     */
    fun post(url: String, json: String, token: String = "", trustedCaPem: String = ""): Boolean =
        postDetailed(url, json, token, trustedCaPem).ok

    /**
     * Same delivery semantics as [post] but returns a structured [AuditAnchorReportOutcome]
     * (HTTP code or sanitized exception class/detail, attempts made, pinned-CA flag) so callers can
     * persist `audit-anchor-report-status.json` for operators. Error details are bounded here and
     * again by [AuditAnchorReportStatus]; no token, PEM or anchor body is ever included.
     */
    fun postDetailed(url: String, json: String, token: String = "", trustedCaPem: String = ""): AuditAnchorReportOutcome {
        val host = hostOf(url)
        if (!isActive(url, trustedCaPem)) {
            logWarn("post skipped host=$host reason=inactive_configuration")
            return AuditAnchorReportOutcome(
                ok = false,
                errorClass = "InactiveConfiguration",
                errorDetail = "reporting is disabled or the URL/CA configuration is invalid",
                attempts = 0,
            )
        }
        val httpsUrl = url.trim().startsWith("https://", ignoreCase = true)
        val pinned = httpsUrl && trustedCaPem.isNotBlank()
        val sslContext: SSLContext? = if (pinned) {
            try {
                pinnedContext(trustedCaPem)
            } catch (error: Exception) {
                logWarn("post skipped host=$host reason=pinned_ca_unusable ${error.javaClass.simpleName}")
                return AuditAnchorReportOutcome(
                    ok = false,
                    errorClass = "PinnedCaUnusable",
                    errorDetail = error.javaClass.simpleName,
                    attempts = 0,
                    pinnedCa = true,
                )
            }
        } else {
            null
        }
        var lastHttpCode: Int? = null
        var lastErrorClass: String? = null
        var lastErrorDetail: String? = null
        var attemptsMade = 0
        for (attempt in 1..MAX_ATTEMPTS) {
            attemptsMade = attempt
            var connection: HttpURLConnection? = null
            var retryable = false
            try {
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
                    if (sslContext != null && this is HttpsURLConnection) {
                        sslSocketFactory = sslContext.socketFactory
                    }
                }
                connection.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                if (code in 200..299) {
                    logInfo("post ok host=$host http=$code attempt=$attempt pinnedCa=$pinned")
                    return AuditAnchorReportOutcome(
                        ok = true,
                        httpCode = code,
                        attempts = attempt,
                        pinnedCa = pinned,
                    )
                }
                retryable = code == 408 || code == 429 || code in 500..599
                lastHttpCode = code
                lastErrorClass = "HttpStatus"
                lastErrorDetail = "HTTP $code"
                logWarn("post failed host=$host http=$code retryable=$retryable attempt=$attempt pinnedCa=$pinned")
            } catch (error: Exception) {
                // Timeout / connection reset / TLS transient etc.: eligible for the single retry.
                retryable = true
                val detail = (error.message ?: "").replace('\n', ' ').take(140)
                lastHttpCode = null
                lastErrorClass = error.javaClass.simpleName
                lastErrorDetail = detail.ifEmpty { error.javaClass.name.take(120) }
                logWarn("post error host=$host attempt=$attempt pinnedCa=$pinned ${error.javaClass.simpleName}: $detail")
            } finally {
                connection?.disconnect()
            }
            if (!retryable || attempt >= MAX_ATTEMPTS) {
                return AuditAnchorReportOutcome(
                    ok = false,
                    httpCode = lastHttpCode,
                    errorClass = lastErrorClass,
                    errorDetail = lastErrorDetail,
                    attempts = attemptsMade,
                    pinnedCa = pinned,
                )
            }
            try {
                Thread.sleep(RETRY_DELAY_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return AuditAnchorReportOutcome(
                    ok = false,
                    httpCode = lastHttpCode,
                    errorClass = "InterruptedException",
                    errorDetail = lastErrorDetail ?: "retry wait interrupted",
                    attempts = attemptsMade,
                    pinnedCa = pinned,
                )
            }
        }
        return AuditAnchorReportOutcome(
            ok = false,
            httpCode = lastHttpCode,
            errorClass = lastErrorClass ?: "UnknownError",
            errorDetail = lastErrorDetail,
            attempts = attemptsMade,
            pinnedCa = pinned,
        )
    }
}
