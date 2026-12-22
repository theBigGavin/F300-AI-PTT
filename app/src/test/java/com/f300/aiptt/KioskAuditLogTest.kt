package com.f300.aiptt

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class KioskAuditLogTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = File(System.getProperty("java.io.tmpdir"), "kiosk-audit-test-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun timestampsAreUtcAndFixedWidth() {
        assertEquals("1970-01-01T00:00:00.000Z", KioskAuditLog.formatUtc(0L))
        assertEquals("2023-11-14T22:13:20.123Z", KioskAuditLog.formatUtc(1_700_000_000_123L))
    }

    @Test
    fun recordsAreAppendedInOrderWithSanitisedFields() {
        val file = File(dir, KioskAuditLog.FILE_NAME)
        KioskAuditLog.record(file, "pin_wrong", "attempts=1 remaining=4", 0L)
        KioskAuditLog.record(file, "exit_granted", "pin=matched", 1_000L)
        KioskAuditLog.record(file, "bad|event\nname", "a|b\nc\r", 2_000L)
        val lines = file.readLines(Charsets.UTF_8)
        assertEquals(3, lines.size)
        assertEquals("1970-01-01T00:00:00.000Z|pin_wrong|attempts=1 remaining=4", lines[0])
        assertEquals("1970-01-01T00:00:01.000Z|exit_granted|pin=matched", lines[1])
        assertEquals("1970-01-01T00:00:02.000Z|badeventname|a/b c ", lines[2])
        assertEquals(3, lines[2].split("|").size)
    }

    @Test
    fun fileIsBoundedAndRotationKeepsWholeNewestLines() {
        val file = File(dir, KioskAuditLog.FILE_NAME)
        for (i in 0 until 2_500) {
            KioskAuditLog.record(file, "pin_wrong", "attempts=5 remaining=0 index=$i", i * 1_000L)
        }
        assertTrue("audit file must stay bounded", file.length() <= KioskAuditLog.MAX_BYTES)
        val text = file.readText(Charsets.UTF_8)
        assertTrue(text.endsWith("index=2499\n"))
        val lines = text.split("\n").filter { it.isNotEmpty() }
        assertTrue("expected many retained lines, got ${lines.size}", lines.size > 100)
        for (line in lines) {
            assertEquals("every retained line must be whole: $line", 3, line.split("|").size)
            assertTrue(line, Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z\\|pin_wrong\\|attempts=5 remaining=0 index=\\d+$").matches(line))
        }
        assertFalse("oldest records must be dropped", text.contains("index=0\n"))
        val indices = lines.map { it.substringAfter("index=").toInt() }
        assertEquals((indices.first()..2499).toList(), indices)
        assertTrue("first retained record should be close to the tail", indices.first() > 1000)
    }

    @Test
    fun blankEventUsesFallbackAndUnwritableTargetsNeverThrow() {
        val file = File(dir, "nested/deep/${KioskAuditLog.FILE_NAME}")
        KioskAuditLog.record(file, "!!", "detail", 0L)
        assertEquals("1970-01-01T00:00:00.000Z|event|detail", file.readLines()[0])
        val asDirectory = File(dir, "is-a-directory").apply { mkdirs() }
        KioskAuditLog.record(asDirectory, "pin_wrong", "attempts=1")
        assertTrue(asDirectory.isDirectory)
        KioskAuditLog.record(File(""), "pin_wrong", "empty-path")
    }

    @Test
    fun bootClockAnchorIsAppendedAsFourthFieldAndOrdersAcrossWallClockRollback() {
        val file = File(dir, KioskAuditLog.FILE_NAME)
        KioskAuditLog.record(
            file,
            "exit_granted",
            "pin=matched",
            nowMs = 1_700_000_000_000L,
            bootCount = 221,
            elapsedMs = 123_456L,
        )
        // Wall clock is moved backwards; monotonic uptime/boot still orders the newer event after.
        KioskAuditLog.record(
            file,
            "exit_denied",
            "reason=no_pin",
            nowMs = 1_699_999_000_000L,
            bootCount = 221,
            elapsedMs = 133_456L,
        )
        val lines = file.readLines(Charsets.UTF_8)
        assertEquals(2, lines.size)
        assertEquals("2023-11-14T22:13:20.000Z|exit_granted|pin=matched|boot=221;up=123456ms", lines[0])
        assertEquals("2023-11-14T21:56:40.000Z|exit_denied|reason=no_pin|boot=221;up=133456ms", lines[1])
        fun uptime(line: String): Long = Regex(";up=(\\d+)ms$").find(line)!!.groupValues[1].toLong()
        assertTrue(uptime(lines[1]) > uptime(lines[0]))
        assertTrue("every anchored line keeps 4 fields", lines.all { it.split("|").size == 4 })
    }

    @Test
    fun invalidOrMissingBootContextIsOmittedForBackwardCompatibility() {
        val file = File(dir, KioskAuditLog.FILE_NAME)
        KioskAuditLog.record(file, "a", "d", 0L, bootCount = -1, elapsedMs = 10L)
        KioskAuditLog.record(file, "b", "d", 0L, bootCount = 221, elapsedMs = -1L)
        KioskAuditLog.record(file, "c", "d", 0L, bootCount = 221, elapsedMs = null)
        KioskAuditLog.record(file, "d", "d", 0L, bootCount = null, elapsedMs = 10L)
        val lines = file.readLines(Charsets.UTF_8)
        assertEquals(4, lines.size)
        for (line in lines) {
            assertEquals("invalid context must keep the legacy three fields: $line", 3, line.split("|").size)
        }
        assertEquals("1970-01-01T00:00:00.000Z|d|d", lines[3])
        assertEquals(null, KioskAuditLog.bootClockTag(-1, 10L))
        assertEquals(null, KioskAuditLog.bootClockTag(221, -1L))
        assertEquals("boot=0;up=0ms", KioskAuditLog.bootClockTag(0, 0L))
    }

    @Test
    fun chainedRecordsVerifyAndHeadTracksLatestHash() {
        val log = File(dir, KioskAuditLog.FILE_NAME)
        val chain = File(dir, KioskAuditLog.CHAIN_FILE)
        KioskAuditLog.record(log, "exit_denied", "reason=no_pin", nowMs = 1_000L, bootCount = 221, elapsedMs = 1_000L, chainFile = chain)
        KioskAuditLog.record(log, "exit_granted", "pin=matched", nowMs = 2_000L, bootCount = 221, elapsedMs = 2_000L, chainFile = chain)
        val lines = log.readLines(Charsets.UTF_8).filter { it.isNotEmpty() }
        assertEquals(2, lines.size)
        assertTrue(lines.all { Regex("\\|seq=\\d+\\|chain=[0-9a-f]{64}$").containsMatchIn(it) })
        assertTrue(lines[0].startsWith("1970-01-01T00:00:01.000Z|exit_denied|reason=no_pin|boot=221;up=1000ms|seq=1|chain="))
        assertTrue(lines[1].startsWith("1970-01-01T00:00:02.000Z|exit_granted|pin=matched|boot=221;up=2000ms|seq=2|chain="))
        val head = chain.readText(Charsets.UTF_8)
        assertTrue(head.contains("seq=2\n"))
        assertTrue(head.contains("oldestSeq=1\n"))
        assertTrue(head.contains("oldestPrev=GENESIS\n"))
        val result = KioskAuditLog.verify(log, chain)
        assertTrue(result.reason, result.ok)
        assertEquals(2, result.chainedLines)
        assertEquals(2L, result.seq)
        assertEquals(lines.last().substringAfterLast("chain="), result.head)
        assertEquals("2\n", head.substringAfter("seq=").take(2))
    }

    @Test
    fun legacyPrefixBeforeChainIsTolerated() {
        val log = File(dir, KioskAuditLog.FILE_NAME)
        val chain = File(dir, KioskAuditLog.CHAIN_FILE)
        KioskAuditLog.record(log, "pin_wrong", "attempts=1 remaining=4", 0L)
        KioskAuditLog.record(log, "lockout_start", "seconds=30 attempts=5", 1_000L, bootCount = 221, elapsedMs = 500L)
        KioskAuditLog.record(log, "lockout_expired", "remaining_s=0 source=tick", 2_000L, bootCount = 221, elapsedMs = 2_000L, chainFile = chain)
        KioskAuditLog.record(log, "exit_granted", "pin=matched", 3_000L, bootCount = 221, elapsedMs = 3_000L, chainFile = chain)
        val result = KioskAuditLog.verify(log, chain)
        assertTrue(result.reason, result.ok)
        assertEquals(4, result.totalLines)
        assertEquals(2, result.chainedLines)
        assertEquals(2L, result.seq)
        assertEquals("1970-01-01T00:00:01.000Z|lockout_start|seconds=30 attempts=5|boot=221;up=500ms", log.readLines()[1])
    }

    @Test
    fun chainDetectsTamperingDeletionInsertionTruncationAndHeadReplacement() {
        val log = File(dir, KioskAuditLog.FILE_NAME)
        val chain = File(dir, KioskAuditLog.CHAIN_FILE)
        for (i in 1..3) {
            KioskAuditLog.record(log, "pin_wrong", "attempts=$i remaining=${4 - i}", nowMs = i * 1_000L, bootCount = 221, elapsedMs = i * 1_000L, chainFile = chain)
        }
        val original = log.readLines(Charsets.UTF_8)
        val originalHead = chain.readText(Charsets.UTF_8)
        fun case(name: String, logLines: List<String>, headText: String = originalHead, withChain: Boolean = true): AuditChainVerification {
            val caseDir = File(dir, name).apply { mkdirs() }
            val caseLog = File(caseDir, KioskAuditLog.FILE_NAME).apply { writeText(logLines.joinToString("\n") + "\n", Charsets.UTF_8) }
            val caseChain = File(caseDir, KioskAuditLog.CHAIN_FILE).apply { if (withChain) writeText(headText, Charsets.UTF_8) }
            return KioskAuditLog.verify(caseLog, caseChain)
        }
        assertTrue("baseline copy must verify", case("ok", original).ok)
        assertFalse("modified record must fail", case("modified", listOf(original[0].replace("attempts=1", "attempts=0")) + original.drop(1)).ok)
        assertFalse("deleted middle record must fail", case("deleted", listOf(original[0], original[2])).ok)
        assertFalse("deleted first chained record must fail", case("deleted-first", original.drop(1)).ok)
        assertFalse("inserted record must fail", case("inserted", listOf(original[0], "1970-01-01T00:00:09.000Z|rogue|injected", original[1], original[2])).ok)
        assertFalse("truncated tail must fail", case("truncated", original.dropLast(1)).ok)
        val headHex = originalHead.lines().first { it.startsWith("head=") }.removePrefix("head=")
        val flippedHead = "head=" + (if (headHex[0] == '0') "1" else "0") + headHex.drop(1)
        assertFalse("replaced head hash must fail", case("headhash", original, originalHead.replace("head=$headHex", flippedHead)).ok)
        assertFalse("missing chain file must fail", case("nohead", original, withChain = false).ok)
        assertFalse("missing chain file for rotated log must fail", case("nohead2", listOf(original[1], original[2]), withChain = false).ok)
        val tamperedChain = original[2].dropLast(1) + (if (original[2].endsWith("0")) "1" else "0")
        assertFalse("modified chain field must fail", case("badchain", listOf(original[0], original[1], tamperedChain)).ok)
    }

    @Test
    fun rotationKeepsTailAndHeadVerifiable() {
        val log = File(dir, KioskAuditLog.FILE_NAME)
        val chain = File(dir, KioskAuditLog.CHAIN_FILE)
        val detail = "pad=" + "x".repeat(230)
        for (i in 1..300) {
            KioskAuditLog.record(log, "pin_wrong", detail, nowMs = i * 1_000L, bootCount = 221, elapsedMs = i.toLong(), chainFile = chain)
        }
        assertTrue("audit log must stay bounded: ${log.length()}", log.length() <= KioskAuditLog.MAX_BYTES)
        val lines = log.readLines(Charsets.UTF_8).filter { it.isNotEmpty() }
        assertTrue("expected rotation to drop oldest chained lines, got ${lines.size}", lines.size in 100..299)
        val result = KioskAuditLog.verify(log, chain)
        assertTrue(result.reason, result.ok)
        assertTrue(result.reason.contains("已轮转"))
        assertEquals(300L, result.seq)
        assertEquals(lines.size, result.chainedLines)
        val earliestSeq = 300L - lines.size + 1L
        val chainText = chain.readText(Charsets.UTF_8)
        assertTrue(chainText.contains("oldestSeq=$earliestSeq\n"))
        assertTrue(chainText.contains("oldestPrev=") && !chainText.contains("oldestPrev=GENESIS\n"))
        // Even the earliest retained record is anchored by oldestPrev stored in the head file.
        val tamperedFirst = (lines[0].replace("|pad=", "|pad=TAMPERED") ) + "\n" + lines.drop(1).joinToString("\n") + "\n"
        val badDir = File(dir, "rotated-tampered").apply { mkdirs() }
        val badLog = File(badDir, KioskAuditLog.FILE_NAME).apply { writeText(tamperedFirst, Charsets.UTF_8) }
        val badChain = File(badDir, KioskAuditLog.CHAIN_FILE).apply { writeText(chainText, Charsets.UTF_8) }
        assertFalse("tampered earliest retained record must fail", KioskAuditLog.verify(badLog, badChain).ok)
        val lastHash = lines.last().substringAfterLast("chain=")
        assertEquals(lastHash, result.head)
        assertTrue(chainText.contains("seq=300\n"))
    }
}
