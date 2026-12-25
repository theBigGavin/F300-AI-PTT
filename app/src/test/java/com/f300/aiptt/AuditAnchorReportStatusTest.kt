package com.f300.aiptt

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
