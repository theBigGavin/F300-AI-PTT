package com.f300.aiptt

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/**
 * Round 133: pure model for `audit-anchor-report-status.json`, written next to `audit-anchor.json`
 * so operators can pull the latest reporting outcome without logcat/root. No token/PEM/URL/body.
 */
class AuditAnchorReportStatusTest {
    private val expectedKeys = setOf(
        "schema", "exportedAt", "attemptedAt", "ok", "httpCode", "errorClass", "errorDetail",
        "attempts", "pinnedCa", "pendingRetained", "retryAttempt",
    )

    @Test
    fun successfulAttemptProducesSuccessStatusAndRoundTrips() {
        val outcome = AuditAnchorReportOutcome(ok = true, httpCode = 200, attempts = 1, pinnedCa = true)
        val status = AuditAnchorReportStatus.fromOutcome(
            outcome, exportedAt = 1_798_120_000_000L, attemptedAt = 1_798_120_000_321L,
            pendingRetained = false, retryAttempt = 0,
        )
        assertTrue(status.ok)
        assertEquals(200, status.httpCode)
        assertNull(status.errorClass)
        assertNull(status.errorDetail)
        assertEquals(1, status.attempts)
        assertTrue(status.pinnedCa)
        assertFalse(status.pendingRetained)
        assertEquals(0, status.retryAttempt)
        val json = AuditAnchorReportStatus.toJson(status)
        val root = JSONObject(json)
        assertEquals("f300-audit-report-status/1", root.getString("schema"))
        assertEquals(expectedKeys, root.keys().asSequence().toSet())
        assertTrue(root.isNull("errorClass"))
        assertTrue(root.isNull("errorDetail"))
        assertEquals("failure details are omitted on success", true, root.isNull("errorDetail"))
        assertEquals(status, AuditAnchorReportStatus.fromJson(json))
    }

    @Test
    fun failedAttemptKeepsHttpCodeClassDetailAndPendingFlags() {
        val outcome = AuditAnchorReportOutcome(
            ok = false, httpCode = 503, errorClass = "HttpStatus", errorDetail = "HTTP 503",
            attempts = 2, pinnedCa = true,
        )
        val status = AuditAnchorReportStatus.fromOutcome(
            outcome, exportedAt = 1_798_120_000_000L, attemptedAt = 1_798_120_000_777L,
            pendingRetained = true, retryAttempt = 3,
        )
        assertFalse(status.ok)
        assertEquals(503, status.httpCode)
        assertEquals("HttpStatus", status.errorClass)
        assertEquals("HTTP 503", status.errorDetail)
        assertEquals(2, status.attempts)
        assertTrue(status.pinnedCa)
        assertTrue(status.pendingRetained)
        assertEquals(3, status.retryAttempt)
        assertEquals(status, AuditAnchorReportStatus.fromJson(AuditAnchorReportStatus.toJson(status)))
    }

    @Test
    fun errorDetailsAreSanitisedTrimmedAndBoundedAndNoTokenOrPemFieldsExist() {
        val raw = "  line1\nline2\r\n" + "x".repeat(400) + "\nEND  "
        val outcome = AuditAnchorReportOutcome(
            ok = false, httpCode = null, errorClass = "SSLHandshakeException\n" + "C".repeat(200),
            errorDetail = raw, attempts = 2, pinnedCa = false,
        )
        val status = AuditAnchorReportStatus.fromOutcome(
            outcome, exportedAt = null, attemptedAt = 42L, pendingRetained = true, retryAttempt = 1,
        )
        assertNull("missing anchor exportedAt stays null", status.exportedAt)
        val detail = assertNotNull(status.errorDetail).let { status.errorDetail!! }
        assertEquals(AuditAnchorReportStatus.MAX_ERROR_DETAIL, detail.length)
        assertFalse(detail.contains('\n'))
        assertFalse(detail.contains('\r'))
        assertEquals(("line1 line2  " + "x".repeat(400)).take(160), detail)
        assertFalse("text beyond the 160-char cap is dropped", detail.contains("END"))
        assertEquals(AuditAnchorReportStatus.MAX_ERROR_CLASS, status.errorClass!!.length)
        assertFalse(status.errorClass!!.contains('\n'))
        val json = AuditAnchorReportStatus.toJson(status)
        val root = JSONObject(json)
        assertEquals(expectedKeys, root.keys().asSequence().toSet())
        assertTrue("no token field", root.isNull("token") && root.isNull("auditAnchorToken"))
        assertFalse(json.contains("Bearer"))
        assertFalse(json.contains("BEGIN CERTIFICATE"))
        assertFalse(json.contains("auditAnchorCaPem"))
        assertEquals(status, AuditAnchorReportStatus.fromJson(json))
    }

    @Test
    fun blankErrorDetailBecomesNullAndSuccessDropsStaleErrorFields() {
        assertNull(AuditAnchorReportStatus.sanitizeDetail("  \n\r "))
        assertNull(AuditAnchorReportStatus.sanitizeDetail(null))
        val outcome = AuditAnchorReportOutcome(ok = true, httpCode = 204, errorClass = "ShouldNotLeak", errorDetail = "ShouldNotLeak", attempts = 1, pinnedCa = false)
        val status = AuditAnchorReportStatus.fromOutcome(outcome, 100L, 200L, pendingRetained = false, retryAttempt = 0)
        assertNull(status.errorClass)
        assertNull(status.errorDetail)
        assertNull(AuditAnchorReportStatus.fromOutcome(outcome, 0L, 200L, false, 0).exportedAt)
    }

    @Test
    fun exportedAtOfReadsAnchorAndToleratesMissingOrMalformedJson() {
        assertEquals(1_798_120_000_000L, AuditAnchorReportStatus.exportedAtOf("""{"schema":"f300-audit-anchor/1","exportedAt":1798120000000,"ok":true}"""))
        assertNull(AuditAnchorReportStatus.exportedAtOf("""{"ok":true}"""))
        assertNull(AuditAnchorReportStatus.exportedAtOf("""{"exportedAt":0}"""))
        assertNull(AuditAnchorReportStatus.exportedAtOf("not json"))
        assertNull(AuditAnchorReportStatus.exportedAtOf(""))
    }

    @Test
    fun fromJsonRejectsWrongSchemaOrMalformedContent() {
        assertNull(AuditAnchorReportStatus.fromJson("not json"))
        assertNull(AuditAnchorReportStatus.fromJson("""{"schema":"other/1","ok":true}"""))
        assertNull(AuditAnchorReportStatus.fromJson("""{"ok":true}"""))
    }

    @Test
    fun describeSuccessShowsHttpCodeTimePinnedCaAndRetryInfo() {
        val utc = TimeZone.getTimeZone("UTC")
        val base = AuditAnchorReportStatus.Status(
            exportedAt = 1L, attemptedAt = 0L, ok = true, httpCode = 200, errorClass = null, errorDetail = null,
            attempts = 1, pinnedCa = true, pendingRetained = false, retryAttempt = 0,
        )
        assertEquals("审计上报：成功 · HTTP 200 · 01-01 00:00:00 · 固定 CA", AuditAnchorReportStatus.describe(base, utc))
        val retried = base.copy(httpCode = 204, attempts = 2, pinnedCa = false, retryAttempt = 3)
        assertEquals(
            "审计上报：成功 · HTTP 204 · 01-01 00:00:00 · 尝试 2 次 · 后台重试 #3",
            AuditAnchorReportStatus.describe(retried, utc),
        )
    }

    @Test
    fun describeFailureTruncatesDetailAndShowsPendingAndRetryFlags() {
        val utc = TimeZone.getTimeZone("UTC")
        val fail = AuditAnchorReportStatus.Status(
            exportedAt = 1L, attemptedAt = 0L, ok = false, httpCode = null,
            errorClass = "SSLHandshakeException",
            errorDetail = "java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.",
            attempts = 2, pinnedCa = false, pendingRetained = true, retryAttempt = 1,
        )
        val text = AuditAnchorReportStatus.describe(fail, utc)
        assertTrue(text, text.startsWith("审计上报：失败 · 01-01 00:00:00 · SSLHandshakeException: "))
        assertTrue("long detail is truncated with an ellipsis: $text", text.contains("…"))
        assertTrue(text.endsWith("· 待补发 · 后台重试 #1"))
        assertFalse("tail beyond the cap is hidden: $text", text.contains("not found."))
        assertFalse(text.contains("token", ignoreCase = true))
        assertFalse(text.contains("BEGIN"))
        val gaveUp = fail.copy(pendingRetained = false, retryAttempt = 5)
        val ended = AuditAnchorReportStatus.describe(gaveUp, utc)
        assertFalse("gave-up status must not claim pending", ended.contains("待补发"))
        assertTrue(ended.contains("后台重试 #5"))
        val httpFail = AuditAnchorReportStatus.Status(
            1L, 0L, false, 503, "HttpStatus", "HTTP 503", 2, false, pendingRetained = true, retryAttempt = 0,
        )
        assertEquals("审计上报：失败 · 01-01 00:00:00 · HttpStatus: HTTP 503 · 待补发", AuditAnchorReportStatus.describe(httpFail, utc))
    }

    @Test
    fun describeUsesTheProvidedTimeZoneAndHandlesMissingErrorFields() {
        val fail = AuditAnchorReportStatus.Status(
            exportedAt = null, attemptedAt = 0L, ok = false, httpCode = null, errorClass = null, errorDetail = null,
            attempts = 2, pinnedCa = false, pendingRetained = true, retryAttempt = 0,
        )
        assertEquals("审计上报：失败 · 01-01 00:00:00 · 待补发", AuditAnchorReportStatus.describe(fail, TimeZone.getTimeZone("UTC")))
        assertEquals("审计上报：失败 · 01-01 08:00:00 · 待补发", AuditAnchorReportStatus.describe(fail, TimeZone.getTimeZone("Asia/Shanghai")))
    }
}
