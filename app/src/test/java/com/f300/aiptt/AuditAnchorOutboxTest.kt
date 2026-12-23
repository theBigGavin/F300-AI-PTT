package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AuditAnchorOutboxTest {
    private fun tempDir(): File = Files.createTempDirectory("f300-anchor-outbox").toFile()

    @Test
    fun saveReadClearRoundTripKeepsPendingAnchorAndResetsAttempts() {
        val dir = tempDir()
        try {
            assertNull("no pending anchor initially", AuditAnchorOutbox.read(dir))
            assertEquals(0, AuditAnchorOutbox.attempts(dir))
            val first = KioskAuditAnchor.exportJson(
                AuditChainVerification(true, "链完整", 43, 4, 4L, "a".repeat(64), 2, true, 3L),
                1798000000000L,
            )
            assertTrue(AuditAnchorOutbox.save(dir, first))
            assertEquals(first, AuditAnchorOutbox.read(dir))
            assertEquals(0, AuditAnchorOutbox.attempts(dir))
            assertFalse("temp file must not be left behind", File(dir, AuditAnchorOutbox.FILE_NAME + ".tmp").exists())

            assertEquals(1, AuditAnchorOutbox.recordAttempt(dir))
            assertEquals(2, AuditAnchorOutbox.recordAttempt(dir))
            assertEquals(2, AuditAnchorOutbox.attempts(dir))

            // A fresh anchor overwrites the pending one and resets the background attempt counter.
            val second = KioskAuditAnchor.exportJson(
                AuditChainVerification(true, "链完整", 44, 5, 5L, "b".repeat(64), 3, true, 3L),
                1798000005000L,
            )
            assertTrue(AuditAnchorOutbox.save(dir, second))
            assertEquals(second, AuditAnchorOutbox.read(dir))
            assertEquals(0, AuditAnchorOutbox.attempts(dir))

            AuditAnchorOutbox.clear(dir)
            assertNull(AuditAnchorOutbox.read(dir))
            assertEquals(0, AuditAnchorOutbox.attempts(dir))
            assertFalse(AuditAnchorOutbox.pendingFile(dir).exists())
            assertFalse(AuditAnchorOutbox.attemptsFile(dir).exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun readRejectsBlankPendingAndCorruptAttemptCounter() {
        val dir = tempDir()
        try {
            AuditAnchorOutbox.pendingFile(dir).writeText("   \n")
            assertNull("blank pending content is not a deliverable anchor", AuditAnchorOutbox.read(dir))
            AuditAnchorOutbox.attemptsFile(dir).writeText("not-a-number")
            assertEquals(0, AuditAnchorOutbox.attempts(dir))
            AuditAnchorOutbox.attemptsFile(dir).writeText("-3")
            assertEquals(0, AuditAnchorOutbox.attempts(dir))
            AuditAnchorOutbox.attemptsFile(dir).writeText("4")
            assertEquals(4, AuditAnchorOutbox.attempts(dir))
            assertEquals(5, AuditAnchorOutbox.recordAttempt(dir))
            assertEquals(5, AuditAnchorOutbox.attempts(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun outboxMetadataMatchesReporterContract() {
        assertEquals("audit-anchor-pending.json", AuditAnchorOutbox.FILE_NAME)
        assertEquals("audit-anchor-pending.attempts", AuditAnchorOutbox.ATTEMPTS_FILE_NAME)
        assertEquals(0x46533001, AuditAnchorOutbox.JOB_ID)
        assertTrue("bounded background attempts", AuditAnchorOutbox.MAX_JOB_ATTEMPTS in 2..10)
        assertTrue("first background retry is delayed, not immediate", AuditAnchorOutbox.RETRY_MIN_LATENCY_MS >= 1_000L)
        assertTrue("backoff is bounded and positive", AuditAnchorOutbox.RETRY_BACKOFF_MS >= 5_000L)
    }
}
