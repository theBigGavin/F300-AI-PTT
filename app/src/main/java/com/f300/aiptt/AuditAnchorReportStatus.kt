package com.f300.aiptt

import org.json.JSONObject

/**
 * Structured result of one audit-anchor delivery attempt (Round 133).
 *
 * [AuditAnchorReporter.postDetailed] returns this for the immediate onResume attempt and for the
 * background JobScheduler retry, so the app can write a small operator-visible status file next to
 * `audit-anchor.json` instead of relying only on logcat. It intentionally carries no token, no PEM,
 * no URL and no anchor body: only timing, outcome, HTTP code, a sanitized exception class/detail and
 * retry/pending flags.
 */
internal data class AuditAnchorReportOutcome(
    val ok: Boolean,
    val httpCode: Int? = null,
    val errorClass: String? = null,
    val errorDetail: String? = null,
    val attempts: Int = 0,
    val pinnedCa: Boolean = false,
)

/**
 * Pure JSON model and sanitizer for `audit-anchor-report-status.json` (schema
 * `f300-audit-report-status/1`). Kept Android-free so it can be unit-tested on the JVM.
 */
internal object AuditAnchorReportStatus {
    const val FILE_NAME = "audit-anchor-report-status.json"
    const val SCHEMA = "f300-audit-report-status/1"
    const val MAX_ERROR_DETAIL = 160
    const val MAX_ERROR_CLASS = 80

    data class Status(
        val exportedAt: Long?,
        val attemptedAt: Long,
        val ok: Boolean,
        val httpCode: Int?,
        val errorClass: String?,
        val errorDetail: String?,
        val attempts: Int,
        val pinnedCa: Boolean,
        val pendingRetained: Boolean,
        val retryAttempt: Int,
    )

    /** Strips line breaks, trims and bounds raw exception/system text before it is written to disk. */
    fun sanitizeDetail(raw: String?): String? =
        raw.orEmpty().replace('\n', ' ').replace('\r', ' ').trim().take(MAX_ERROR_DETAIL).takeIf { it.isNotEmpty() }

    private fun sanitizeClass(raw: String?): String? =
        raw.orEmpty().replace('\n', ' ').replace('\r', ' ').trim().take(MAX_ERROR_CLASS).takeIf { it.isNotEmpty() }

    fun fromOutcome(
        outcome: AuditAnchorReportOutcome,
        exportedAt: Long?,
        attemptedAt: Long,
        pendingRetained: Boolean,
        retryAttempt: Int,
    ): Status = Status(
        exportedAt = exportedAt?.takeIf { it > 0L },
        attemptedAt = attemptedAt,
        ok = outcome.ok,
        httpCode = if (outcome.ok || outcome.httpCode != null) outcome.httpCode else null,
        errorClass = if (outcome.ok) null else sanitizeClass(outcome.errorClass),
        errorDetail = if (outcome.ok) null else sanitizeDetail(outcome.errorDetail),
        attempts = outcome.attempts.coerceAtLeast(0),
        pinnedCa = outcome.pinnedCa,
        pendingRetained = pendingRetained,
        retryAttempt = retryAttempt.coerceAtLeast(0),
    )

    /** Extracts the anchor's exportedAt for correlating the status with audit-anchor.json; null if unreadable. */
    fun exportedAtOf(anchorJson: String): Long? = try {
        JSONObject(anchorJson).optLong("exportedAt", 0L).takeIf { it > 0L }
    } catch (_: Exception) {
        null
    }

    fun toJson(status: Status): String {
        val root = JSONObject()
        root.put("schema", SCHEMA)
        root.put("exportedAt", status.exportedAt?.let { it as Any } ?: JSONObject.NULL)
        root.put("attemptedAt", status.attemptedAt)
        root.put("ok", status.ok)
        root.put("httpCode", status.httpCode?.let { it as Any } ?: JSONObject.NULL)
        root.put("errorClass", status.errorClass?.let { it as Any } ?: JSONObject.NULL)
        root.put("errorDetail", status.errorDetail?.let { it as Any } ?: JSONObject.NULL)
        root.put("attempts", status.attempts)
        root.put("pinnedCa", status.pinnedCa)
        root.put("pendingRetained", status.pendingRetained)
        root.put("retryAttempt", status.retryAttempt)
        return root.toString(2) + "\n"
    }

    fun fromJson(json: String): Status? {
        return try {
            val root = JSONObject(json)
            if (root.optString("schema") != SCHEMA) return null
            Status(
                exportedAt = if (root.isNull("exportedAt")) null else root.optLong("exportedAt"),
                attemptedAt = root.optLong("attemptedAt", 0L),
                ok = root.optBoolean("ok", false),
                httpCode = if (root.isNull("httpCode")) null else root.optInt("httpCode"),
                errorClass = if (root.isNull("errorClass")) null else root.optString("errorClass"),
                errorDetail = if (root.isNull("errorDetail")) null else root.optString("errorDetail"),
                attempts = root.optInt("attempts", 0),
                pinnedCa = root.optBoolean("pinnedCa", false),
                pendingRetained = root.optBoolean("pendingRetained", false),
                retryAttempt = root.optInt("retryAttempt", 0),
            )
        } catch (_: Exception) {
            null
        }
    }
}
