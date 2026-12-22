package com.f300.aiptt

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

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

    // ---------- Round 80: device-bound HMAC over the hash chain (fake signer in JVM tests) ----------

    private val testKey = "unit-test-audit-hmac-key-256-bit".toByteArray(Charsets.UTF_8)

    private fun hmacHex(key: ByteArray, message: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun signer(key: ByteArray = testKey) = AuditMacSigner { message -> hmacHex(key, message) }

    private fun sha256(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun copyCase(name: String, lines: List<String>, chainText: String): Pair<File, File> {
        val caseDir = File(dir, name).apply { mkdirs() }
        val caseLog = File(caseDir, KioskAuditLog.FILE_NAME).apply { writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8) }
        val caseChain = File(caseDir, KioskAuditLog.CHAIN_FILE).apply { writeText(chainText, Charsets.UTF_8) }
        return caseLog to caseChain
    }

    @Test
    fun deviceMacIsWrittenAndVerifiedWithTheMatchingSignerOnly() {
        val log = File(dir, KioskAuditLog.FILE_NAME)
        val chain = File(dir, KioskAuditLog.CHAIN_FILE)
        val signer = signer()
        KioskAuditLog.record(log, "exit_denied", "reason=no_pin", nowMs = 1_000L, bootCount = 221, elapsedMs = 1_000L, chainFile = chain, signer = signer)
        KioskAuditLog.record(log, "exit_granted", "pin=matched", nowMs = 2_000L, bootCount = 221, elapsedMs = 2_000L, chainFile = chain, signer = signer)
        val lines = log.readLines(Charsets.UTF_8).filter { it.isNotEmpty() }
        assertEquals(2, lines.size)
        val fields = lines.map { it.split("|") }
        assertTrue(lines.toString(), fields.all { it.size == 7 && Regex("chain=[0-9a-f]{64}").matches(it[5]) && Regex("mac=[0-9a-f]{64}").matches(it[6]) })
        val head = chain.readText(Charsets.UTF_8)
        assertTrue(head.contains("macFromSeq=1\n"))
        assertTrue(head.contains("mac=${lines.last().substringAfterLast("|mac=")}\n"))
        val verified = KioskAuditLog.verify(log, chain, signer = signer, requireMac = true)
        assertTrue(verified.reason, verified.ok)
        assertTrue(verified.macVerified)
        assertEquals(2, verified.macProtectedLines)
        assertEquals(1L, verified.macFromSeq)
        assertTrue(verified.reason.contains("设备 MAC 校验通过（2 条）"))
        // Structural-only check (e.g. offline tool without the device key) still verifies the chain.
        val structural = KioskAuditLog.verify(log, chain)
        assertTrue(structural.reason, structural.ok)
        assertFalse(structural.macVerified)
        assertEquals(2, structural.macProtectedLines)
        // A different key must not verify.
        val wrong = KioskAuditLog.verify(log, chain, signer = signer("another-key".toByteArray()), requireMac = true)
        assertFalse(wrong.ok)
        assertTrue(wrong.reason, wrong.reason.contains("设备 MAC 校验失败"))
        // Flipping one MAC hex digit must fail.
        val flippedMac = lines[1].dropLast(1) + (if (lines[1].endsWith("0")) "1" else "0")
        val (badLog, badChain) = copyCase("badmac", listOf(lines[0], flippedMac), head)
        val bad = KioskAuditLog.verify(badLog, badChain, signer = signer, requireMac = true)
        assertFalse(bad.ok)
        assertTrue(bad.reason, bad.reason.contains("MAC 校验失败") || bad.reason.contains("MAC 与链头不一致"))
    }

    @Test
    fun rootRecomputedChainWithoutKeystoreKeyFailsMacVerification() {
        val log = File(dir, KioskAuditLog.FILE_NAME)
        val chain = File(dir, KioskAuditLog.CHAIN_FILE)
        val signer = signer()
        for (i in 1..3) {
            KioskAuditLog.record(log, "exit_denied", "reason=no_pin attempt=$i", nowMs = i * 1_000L, bootCount = 221, elapsedMs = i * 1_000L, chainFile = chain, signer = signer)
        }
        val original = log.readLines(Charsets.UTF_8).filter { it.isNotEmpty() }
        val oldMacs = original.map { it.substringAfterLast("|mac=") }
        // Attacker edits the middle record and recomputes the entire unkeyed SHA-256 chain and head,
        // keeping the old MAC hex values (the Keystore key is non-exportable, so they cannot forge them).
        val editedPayloads = original.mapIndexed { index, line ->
            val base = line.substringBefore("|chain=")
            if (index == 1) base.replace("attempt=2", "attempt=9") else base
        }
        val rebuilt = ArrayList<String>()
        var previous = KioskAuditLog.CHAIN_GENESIS
        for ((index, base) in editedPayloads.withIndex()) {
            val seq = index + 1L
            // `base` is the payload plus `|seq=<n>`; chain = sha256(prev + "|" + base).
            val digest = sha256("$previous|$base")
            rebuilt.add("$base|chain=$digest|mac=${oldMacs[index]}")
            previous = digest
        }
        val forgedHead = "seq=3\noldestSeq=1\noldestPrev=GENESIS\nhead=$previous\nmac=${oldMacs.last()}\nmacFromSeq=1\n"
        val (forgedLog, forgedChain) = copyCase("forged", rebuilt, forgedHead)
        // Unkeyed chain is internally consistent...
        val offline = KioskAuditLog.verify(forgedLog, forgedChain)
        assertTrue("recomputed unkeyed chain looks structurally valid: ${offline.reason}", offline.ok)
        assertFalse(offline.macVerified)
        // ...but the app with the device signer detects the recomputation.
        val app = KioskAuditLog.verify(forgedLog, forgedChain, signer = signer, requireMac = true)
        assertFalse(app.ok)
        assertTrue(app.reason, app.reason.contains("设备 MAC 校验失败"))
        assertEquals(3, app.macProtectedLines)
        // A forged head that drops MAC metadata is rejected when the Keystore key exists.
        val legacyHead = "seq=3\noldestSeq=1\noldestPrev=GENESIS\nhead=$previous\n"
        val (strippedLog, strippedChain) = copyCase("stripped-head", rebuilt.map { it.substringBefore("|mac=") }, legacyHead)
        val downgraded = KioskAuditLog.verify(strippedLog, strippedChain, signer = signer, requireMac = true)
        assertFalse(downgraded.ok)
        assertTrue(downgraded.reason, downgraded.reason.contains("缺少设备 MAC"))
        // Keeping the MAC fields in the head but stripping one line MAC is also rejected.
        val (strippedLine, keptHeadChain) = copyCase("stripped-line", listOf(rebuilt[0].substringBefore("|mac="), rebuilt[1].substringBefore("|mac="), rebuilt[2]), forgedHead)
        val missing = KioskAuditLog.verify(strippedLine, keptHeadChain, signer = signer, requireMac = true)
        assertFalse(missing.ok)
        assertTrue(missing.reason, missing.reason.contains("缺少设备 MAC"))
    }

    @Test
    fun upgradedDeviceKeepsLegacyChainPrefixAndStartsMacAtFirstKeyedRecord() {
        val log = File(dir, KioskAuditLog.FILE_NAME)
        val chain = File(dir, KioskAuditLog.CHAIN_FILE)
        val signer = signer()
        // Round 77 lines already on the device: hash chain only, no MAC.
        KioskAuditLog.record(log, "exit_denied", "reason=no_pin", nowMs = 1_000L, bootCount = 221, elapsedMs = 1_000L, chainFile = chain)
        KioskAuditLog.record(log, "exit_denied", "reason=no_pin", nowMs = 2_000L, bootCount = 221, elapsedMs = 2_000L, chainFile = chain)
        // New build with Keystore signer appends seq 3/4.
        KioskAuditLog.record(log, "exit_denied", "reason=no_pin", nowMs = 3_000L, bootCount = 221, elapsedMs = 3_000L, chainFile = chain, signer = signer)
        KioskAuditLog.record(log, "exit_denied", "reason=no_pin", nowMs = 4_000L, bootCount = 221, elapsedMs = 4_000L, chainFile = chain, signer = signer)
        val lines = log.readLines(Charsets.UTF_8).filter { it.isNotEmpty() }
        assertFalse("seq=1 legacy line has no MAC", lines[0].contains("|mac="))
        assertFalse("seq=2 legacy line has no MAC", lines[1].contains("|mac="))
        assertTrue(lines[2].contains("|seq=3|chain=") && lines[2].contains("|mac="))
        assertTrue(lines[3].contains("|seq=4|chain=") && lines[3].contains("|mac="))
        val head = chain.readText(Charsets.UTF_8)
        assertTrue(head.contains("macFromSeq=3\n"))
        val verified = KioskAuditLog.verify(log, chain, signer = signer, requireMac = true)
        assertTrue(verified.reason, verified.ok)
        assertTrue(verified.macVerified)
        assertEquals(2, verified.macProtectedLines)
        assertEquals(3L, verified.macFromSeq)
        assertEquals(4, verified.chainedLines)
        // Removing the MAC metadata (head and/or lines) to downgrade back to legacy is rejected
        // while the Keystore key exists.
        val legacyHead = head.lines().filterNot { it.startsWith("mac=") || it.startsWith("macFromSeq=") }.joinToString("\n") + "\n"
        val strippedLines = lines.map { it.substringBefore("|mac=") }
        val (downLog, downChain) = copyCase("downgrade", strippedLines, legacyHead)
        val down = KioskAuditLog.verify(downLog, downChain, signer = signer, requireMac = true)
        assertFalse(down.ok)
        assertTrue(down.reason, down.reason.contains("缺少设备 MAC"))
        // Old lines without MAC remain valid as history when the MAC-bearing records are intact.
        val noRequire = KioskAuditLog.verify(log, chain, signer = signer, requireMac = false)
        assertTrue(noRequire.ok && noRequire.macVerified)
    }

    @Test
    fun rotationWithDeviceMacsStaysVerifiableAndTamperEvident() {
        val log = File(dir, KioskAuditLog.FILE_NAME)
        val chain = File(dir, KioskAuditLog.CHAIN_FILE)
        val signer = signer()
        val detail = "pad=" + "y".repeat(230)
        for (i in 1..300) {
            KioskAuditLog.record(log, "pin_wrong", detail, nowMs = i * 1_000L, bootCount = 221, elapsedMs = i.toLong(), chainFile = chain, signer = signer)
        }
        assertTrue("audit log must stay bounded: ${log.length()}", log.length() <= KioskAuditLog.MAX_BYTES)
        val lines = log.readLines(Charsets.UTF_8).filter { it.isNotEmpty() }
        assertTrue("expected rotation to drop oldest chained lines, got ${lines.size}", lines.size in 100..299)
        assertTrue(lines.all { Regex("\\|mac=[0-9a-f]{64}$").containsMatchIn(it) })
        val verified = KioskAuditLog.verify(log, chain, signer = signer, requireMac = true)
        assertTrue(verified.reason, verified.ok)
        assertTrue(verified.macVerified)
        assertTrue(verified.reason.contains("已轮转"))
        assertEquals(300L, verified.seq)
        assertEquals(lines.size, verified.macProtectedLines)
        assertEquals(1L, verified.macFromSeq)
        val chainText = chain.readText(Charsets.UTF_8)
        assertTrue(chainText.contains("oldestPrev=") && !chainText.contains("oldestPrev=GENESIS\n"))
        val tamperedFirst = (lines[0].replace("|pad=", "|pad=TAMPERED")) + "\n" + lines.drop(1).joinToString("\n") + "\n"
        val (badLog, badChain) = copyCase("rotated-mac-tampered", tamperedFirst.split("\n").filter { it.isNotEmpty() }, chainText)
        assertFalse(KioskAuditLog.verify(badLog, badChain, signer = signer, requireMac = true).ok)
    }

    @Test
    fun legacyChainWithoutMacIsRejectedOnceDeviceKeyIsRequired() {
        val log = File(dir, KioskAuditLog.FILE_NAME)
        val chain = File(dir, KioskAuditLog.CHAIN_FILE)
        KioskAuditLog.record(log, "exit_denied", "reason=no_pin", nowMs = 1_000L, bootCount = 221, elapsedMs = 1_000L, chainFile = chain)
        val legacy = KioskAuditLog.verify(log, chain)
        assertTrue(legacy.reason, legacy.ok)
        assertFalse(legacy.macVerified)
        assertTrue(legacy.reason.contains("设备 MAC 尚未启用"))
        val required = KioskAuditLog.verify(log, chain, signer = signer(), requireMac = true)
        assertFalse(required.ok)
        assertTrue(required.reason, required.reason.contains("缺少设备 MAC"))
    }
}
