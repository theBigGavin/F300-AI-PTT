package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class KioskAuditAnchorTest {
    private val head = "f28c1d7df0443e3becd5618829a55b8881087299459361699ff3504aee3b35ba"

    @Test
    fun shortHeadShowsPrefixAndSuffixAndRejectsNonFingerprints() {
        assertEquals("f28c1d7d…3b35ba", KioskAuditAnchor.shortHead(head))
        assertEquals("f28c1d7d…3b35ba", KioskAuditAnchor.shortHead("  " + head.uppercase() + "  "))
        assertNull(KioskAuditAnchor.shortHead(null))
        assertNull(KioskAuditAnchor.shortHead(""))
        assertNull(KioskAuditAnchor.shortHead("f28c1d7d"))
        assertNull(KioskAuditAnchor.shortHead("z".repeat(64)))
        assertNull(KioskAuditAnchor.shortHead(head + "0"))
    }

    @Test
    fun statusLineAppendsAnchorOnlyWhenVerificationSucceeded() {
        val normal = KioskAuditAnchor.statusLine(true, "", 4, 2, true, head)
        assertEquals("审计完整性：正常 · 4 条链式记录，2 条设备 MAC 校验通过 · 链头 f28c1d7d…3b35ba", normal)
        assertFalse("screen line must not expose the full 64-hex head", normal.contains(head))
        val legacy = KioskAuditAnchor.statusLine(true, "", 4, 0, false, head)
        assertTrue(legacy.startsWith("审计完整性：正常（仅哈希链）· 4 条链式记录；设备 MAC 尚未启用"))
        assertTrue(legacy.endsWith("· 链头 f28c1d7d…3b35ba"))
        // An abnormal result must never present an anchor as if it were trustworthy.
        val bad = KioskAuditAnchor.statusLine(false, "MAC 校验失败", 4, 2, true, head)
        assertEquals("审计完整性：异常 · MAC 校验失败", bad)
        assertFalse(bad.contains("链头"))
        // No valid head: keep the old status wording without a dangling separator.
        assertEquals(
            "审计完整性：正常 · 4 条链式记录，2 条设备 MAC 校验通过",
            KioskAuditAnchor.statusLine(true, "", 4, 2, true, null),
        )
    }

    @Test
    fun contentDescriptionExposesFullHeadAndMacStartForExactExternalComparison() {
        val cd = KioskAuditAnchor.contentDescription(true, "", head, 3L, 4, 2)
        assertTrue(cd.contains("完整链头 $head"))
        assertTrue(cd.contains("MAC 起始序号 3"))
        assertTrue(cd.contains("4 条链式记录，2 条设备 MAC 校验通过"))
        val legacy = KioskAuditAnchor.contentDescription(true, "", head, null, 4, 0)
        assertTrue(legacy.contains("MAC 尚未启用"))
        val bad = KioskAuditAnchor.contentDescription(false, "MAC 校验失败", head, 3L, 4, 2)
        assertTrue(bad.startsWith("Kiosk 审计完整性状态：异常 · MAC 校验失败"))
        assertFalse(bad.contains(head))
    }

    @Test
    fun exportJsonCarriesVerifiedAnchorAndNeverExportsAnUnverifiedHead() {
        val good = AuditChainVerification(true, "", 43, 4, 4L, head, 2, true, 3L)
        val json = KioskAuditAnchor.exportJson(good, 1798000000000L)
        assertTrue(json.contains("\"schema\": \"f300-audit-anchor/1\""))
        assertTrue(json.contains("\"ok\": true"))
        assertTrue(json.contains("\"totalLines\": 43"))
        assertTrue(json.contains("\"chainedLines\": 4"))
        assertTrue(json.contains("\"seq\": 4"))
        assertTrue(json.contains("\"head\": \"$head\""))
        assertTrue(json.contains("\"shortHead\": \"f28c1d7d…3b35ba\""))
        assertTrue(json.contains("\"macProtectedLines\": 2"))
        assertTrue(json.contains("\"macVerified\": true"))
        assertTrue(json.contains("\"macFromSeq\": 3"))
        assertTrue(json.contains("\"exportedAt\": 1798000000000"))

        val bad = AuditChainVerification(false, "MAC 校验失败 \"x\"\n", 43, 4, 4L, head, 2, true, 3L)
        val badJson = KioskAuditAnchor.exportJson(bad, 1798000000001L)
        assertTrue(badJson.contains("\"ok\": false"))
        assertTrue(badJson.contains("\"head\": null"))
        assertTrue(badJson.contains("\"shortHead\": null"))
        assertTrue(badJson.contains("\"macFromSeq\": null"))
        assertFalse("abnormal verification must not export the unverified head", badJson.contains(head))
        assertTrue(badJson.contains("MAC 校验失败 \\\"x\\\"\\n"))
    }

    @Test
    fun writeExportReplacesTheAnchorAndLeavesNoTempFile() {
        val dir = Files.createTempDirectory("f300-audit-anchor").toFile()
        try {
            val file = File(dir, KioskAuditAnchor.EXPORT_FILE_NAME)
            val first = AuditChainVerification(true, "", 43, 4, 4L, head, 2, true, 3L)
            assertTrue(KioskAuditAnchor.writeExport(file, first, 111L))
            assertTrue(file.readText().contains("\"exportedAt\": 111"))
            assertTrue(file.readText().contains(head))
            val second = AuditChainVerification(true, "", 44, 5, 5L, "a".repeat(64), 3, true, 3L)
            assertTrue(KioskAuditAnchor.writeExport(file, second, 222L))
            val text = file.readText()
            assertTrue(text.contains("\"exportedAt\": 222"))
            assertTrue(text.contains("\"head\": \"${"a".repeat(64)}\""))
            assertFalse(text.contains(head))
            assertFalse(File(dir, KioskAuditAnchor.EXPORT_FILE_NAME + ".tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
