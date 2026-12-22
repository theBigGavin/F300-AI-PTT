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
}
