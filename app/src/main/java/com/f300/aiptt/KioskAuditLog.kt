package com.f300.aiptt

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Result of verifying a Kiosk audit log against its hash-chain head file. */
internal data class AuditChainVerification(
    val ok: Boolean,
    val reason: String,
    val totalLines: Int,
    val chainedLines: Int,
    val seq: Long?,
    val head: String?,
    val macProtectedLines: Int = 0,
    val macVerified: Boolean = false,
    val macFromSeq: Long? = null,
)

/**
 * Small append-only local audit trail for Kiosk exit attempts. One UTF-8 line per event:
 * `yyyy-MM-ddTHH:mm:ss.SSSZ|event|detail` in UTC, optionally followed by a fourth field
 * `boot=<BOOT_COUNT>;up=<elapsedRealtime>ms`, and — when a chain file is supplied by the caller —
 * `|seq=<n>|chain=<sha256 hex>` as the newest fields. The wall-clock first field alone is not
 * trusted (the device clock can be changed); the monotonic boot counter + uptime anchor lets an
 * operator order/compare events across wall-clock changes and reboots.
 *
 * With [record]'s `chainFile` the log is also tamper-evident: each chained record carries its
 * global sequence number and `chain = sha256(prevChain + "|" + payload + "|seq=" + seq)` (first
 * record uses `GENESIS`). The chain file stores the newest `seq`/`head` plus the oldest retained
 * chained record's `oldestSeq` and its predecessor hash `oldestPrev`, so even after 64 KiB rotation
 * the earliest retained record is verified and deleting/inserting/editing/truncating any chained
 * record breaks verification in [verify] (and the offline mirror
 * `tools/release/verify_kiosk_audit.py`).
 *
 * When a [AuditMacSigner] is supplied (production: [AndroidKeyStoreAuditSigner], a non-exportable
 * Android Keystore HMAC-SHA256 key), chained records written from that point also carry
 * `|mac=<hex>` where `mac = HMAC-SHA256(key, "f300-kiosk-audit-v1|seq=<n>|chain=<chain>")`; the
 * chain file records the newest `mac` and `macFromSeq`. [verify] with the signer checks every MAC
 * in constant time, so recomputing the unkeyed SHA-256 chain/head after editing records no longer
 * passes in-app verification. Records before `macFromSeq` (Round 77 chained lines on upgraded
 * devices) remain legacy hash-chain history; once the Keystore key exists the app passes
 * `requireMac=true`, which rejects a chain/head with MAC metadata stripped or rolled back to the
 * legacy format. Local root/app-private deletion of the whole audit trail (or app data, which also
 * destroys the Keystore key) still cannot be prevented by a local file; external anchoring remains
 * the complement for rollback resistance. The offline Python verifier can check the unkeyed chain
 * and MAC structural presence but cannot verify HMAC without the device-bound key.
 *
 * Stored in app-private files/ with owner-only permissions, bounded to [MAX_BYTES] by dropping the
 * oldest whole lines. Never receives a PIN; details are sanitised (newlines/pipes) before writing.
 * Failures are swallowed so auditing can never block the exit dialog or crash the app.
 */
internal object KioskAuditLog {
    const val FILE_NAME = "kiosk_audit.log"
    const val CHAIN_FILE = "kiosk_audit.chain"
    const val MAX_BYTES = 64 * 1024
    const val CHAIN_GENESIS = "GENESIS"
    private const val MAX_DETAIL_CHARS = 240
    private val CHAIN_FIELD = Regex("\\|seq=(\\d+)\\|chain=([0-9a-f]{64})(?:\\|mac=([0-9a-f]{64}))?$")
    private val HEAD_FIELDS = Regex("[0-9a-f]{64}")
    private const val MAC_CONTEXT = "f300-kiosk-audit-v1"

    private data class ChainEntry(val index: Int, val base: String, val seq: Long, val chain: String, val mac: String?)

    private data class HeadState(
        val seq: Long,
        val oldestSeq: Long,
        val oldestPrev: String,
        val head: String,
        val mac: String? = null,
        val macFromSeq: Long? = null,
    )

    @Synchronized
    fun record(
        file: File,
        event: String,
        detail: String = "",
        nowMs: Long = System.currentTimeMillis(),
        bootCount: Int? = null,
        elapsedMs: Long? = null,
        chainFile: File? = null,
        signer: AuditMacSigner? = null,
    ) {
        try {
            val safeEvent = event.filter { it.isLetterOrDigit() || it == '_' }.take(32).ifEmpty { "event" }
            val safeDetail = detail.replace('\n', ' ').replace('\r', ' ').replace('|', '/').take(MAX_DETAIL_CHARS)
            val bootTag = bootClockTag(bootCount, elapsedMs)
            val payload = if (bootTag == null) "${formatUtc(nowMs)}|$safeEvent|$safeDetail" else "${formatUtc(nowMs)}|$safeEvent|$safeDetail|$bootTag"
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val existing = if (file.isFile) file.readBytes() else ByteArray(0)

            if (chainFile == null) {
                val line = "$payload\n".toByteArray(Charsets.UTF_8)
                if (line.size > MAX_BYTES) return
                writeBounded(file, existing, line)
                return
            }

            val previous = readHead(chainFile)
            val seq = (previous?.seq ?: 0L) + 1L
            val prevHash = previous?.head ?: CHAIN_GENESIS
            val base = "$payload|seq=$seq"
            val digest = sha256Hex("$prevHash|$base")
            val mac = signer?.macHex(macMessage(seq, digest))?.lowercase()?.takeIf { HEAD_FIELDS.matches(it) }
            val macFromSeq = when {
                mac != null -> previous?.macFromSeq ?: seq
                else -> previous?.macFromSeq
            }
            val line = "$base|chain=$digest" + (if (mac != null) "|mac=$mac" else "") + "\n"
            val lineBytes = line.toByteArray(Charsets.UTF_8)
            if (lineBytes.size > MAX_BYTES) return
            var state = HeadState(
                seq = seq,
                oldestSeq = previous?.oldestSeq ?: 1L,
                oldestPrev = previous?.oldestPrev ?: CHAIN_GENESIS,
                head = digest,
                mac = mac ?: previous?.mac,
                macFromSeq = macFromSeq,
            )
            if (existing.size + lineBytes.size > MAX_BYTES) {
                val all = existing + lineBytes
                // Start at a whole-line boundary so the oldest retained record is never partial.
                var start = all.size - MAX_BYTES
                while (start < all.size && all[start] != '\n'.code.toByte()) start++
                if (start >= all.size) start = all.size - lineBytes.size
                val kept = all.copyOfRange(start, all.size)
                // Re-anchor the earliest retained chained record to the predecessor that was dropped.
                val allText = String(all, Charsets.UTF_8)
                val keptEntries = parseChainEntries(String(kept, Charsets.UTF_8), 0)
                val firstRetained = keptEntries.firstOrNull()
                if (firstRetained != null) {
                    state = state.copy(oldestSeq = firstRetained.seq, oldestPrev = predecessorHash(allText, firstRetained.seq))
                }
                writeKept(file, kept)
            } else {
                FileOutputStream(file, true).use { it.write(lineBytes) }
                harden(file)
            }
            writeHead(chainFile, state)
        } catch (_: Throwable) {
            // Audit is best-effort; never influence authentication or the UI.
        }
    }

    private fun writeBounded(file: File, existing: ByteArray, line: ByteArray) {
        val parent = file.parentFile
        if (existing.size + line.size > MAX_BYTES) {
            val all = existing + line
            var start = all.size - MAX_BYTES
            while (start < all.size && all[start] != '\n'.code.toByte()) start++
            if (start >= all.size) start = all.size - line.size
            writeKept(file, all.copyOfRange(start, all.size))
        } else {
            FileOutputStream(file, true).use { it.write(line) }
            harden(file)
        }
    }

    private fun writeKept(file: File, kept: ByteArray) {
        val parent = file.parentFile
        val temp = File(parent, "$FILE_NAME.tmp")
        temp.writeBytes(kept)
        harden(temp)
        if (temp.renameTo(file)) {
            harden(file)
        } else {
            temp.delete()
            file.writeBytes(kept)
            harden(file)
        }
    }

    internal fun formatUtc(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(ms))

    /**
     * Monotonic audit anchor. [bootCount] is Settings.Global.BOOT_COUNT and [elapsedMs] is
     * SystemClock.elapsedRealtime() at the moment of the event; both include deep sleep. Returns
     * null when the caller has no valid context, preserving the legacy three-field line.
     */
    internal fun bootClockTag(bootCount: Int?, elapsedMs: Long?): String? =
        if (bootCount != null && elapsedMs != null && bootCount >= 0 && elapsedMs >= 0) {
            "boot=$bootCount;up=${elapsedMs}ms"
        } else {
            null
        }

    /**
     * Verifies the audit log against its chain head file. Legacy lines (without chain/seq fields)
     * are allowed only as a prefix before the first chained line and are reported as unverified
     * legacy history. Chained records must be contiguous from the chain file's oldestSeq through
     * seq, each hash must match its predecessor and payload, and the newest hash must equal head.
     */
    internal fun verify(
        file: File,
        chainFile: File,
        signer: AuditMacSigner? = null,
        requireMac: Boolean = false,
    ): AuditChainVerification {
        val lines = if (file.isFile) file.readLines(Charsets.UTF_8).filter { it.isNotEmpty() } else emptyList()
        val head = readHead(chainFile)
        val chained = ArrayList<ChainEntry>()
        var firstChained = -1
        for ((index, line) in lines.withIndex()) {
            val match = CHAIN_FIELD.find(line)
            if (match != null) {
                val seq = match.groupValues[1].toLongOrNull()
                if (seq == null || seq <= 0L) {
                    return AuditChainVerification(false, "第 ${index + 1} 行 seq 无效", lines.size, chained.size, head?.seq, head?.head)
                }
                if (firstChained < 0) firstChained = index
                chained.add(ChainEntry(index, line.substring(0, match.range.first), seq, match.groupValues[2], match.groupValues[3].takeIf { it.isNotEmpty() }))
            } else if (firstChained >= 0) {
                return AuditChainVerification(false, "第 ${index + 1} 行在链开始后缺少有效的 seq/chain/mac 字段", lines.size, chained.size, head?.seq, head?.head)
            }
        }
        if (chained.isEmpty()) {
            return if (head == null) {
                AuditChainVerification(true, "仅旧格式记录（尚无链式记录）", lines.size, 0, null, null)
            } else {
                AuditChainVerification(false, "chain 文件存在但日志中没有链式记录", lines.size, 0, head.seq, head.head)
            }
        }
        if (head == null) {
            return AuditChainVerification(false, "缺少 kiosk_audit.chain 链头文件", lines.size, chained.size, null, null)
        }
        val expectedCount = head.seq - head.oldestSeq + 1L
        if (expectedCount != chained.size.toLong()) {
            return AuditChainVerification(false, "链式记录数 ${chained.size} 与链头范围 oldestSeq=${head.oldestSeq}..seq=${head.seq} 不一致（可能删除或插入了记录）", lines.size, chained.size, head.seq, head.head)
        }
        if (chained.first().seq != head.oldestSeq) {
            return AuditChainVerification(false, "首条链式记录序号 ${chained.first().seq} 与链头 oldestSeq=${head.oldestSeq} 不一致", lines.size, chained.size, head.seq, head.head)
        }
        for (i in 1 until chained.size) {
            if (chained[i].seq != chained[i - 1].seq + 1L) {
                return AuditChainVerification(false, "第 ${chained[i].index + 1} 行序号 ${chained[i].seq} 不连续（前一条为 ${chained[i - 1].seq}）", lines.size, chained.size, head.seq, head.head)
            }
        }
        val firstExpected = sha256Hex("${head.oldestPrev}|${chained[0].base}|seq=${chained[0].seq}")
        if (firstExpected != chained[0].chain) {
            return AuditChainVerification(false, "第 ${chained[0].index + 1} 行（seq=${chained[0].seq}）链式哈希不匹配（可能被篡改，或链头锚点被替换）", lines.size, chained.size, head.seq, head.head)
        }
        for (i in 1 until chained.size) {
            val expected = sha256Hex("${chained[i - 1].chain}|${chained[i].base}|seq=${chained[i].seq}")
            if (expected != chained[i].chain) {
                return AuditChainVerification(false, "第 ${chained[i].index + 1} 行（seq=${chained[i].seq}）链式哈希不匹配（记录被修改、插入或删除）", lines.size, chained.size, head.seq, head.head)
            }
        }
        if (chained.last().seq != head.seq || chained.last().chain != head.head) {
            return AuditChainVerification(false, "日志末尾 seq/哈希与链头文件不一致（尾部被截断、追加或链头被替换）", lines.size, chained.size, head.seq, head.head)
        }
        val baseNote = if (head.oldestSeq > 1L) {
            "链完整（已轮转：共 ${head.seq} 条链式记录，日志保留 seq ${head.oldestSeq}..${head.seq}；最早保留记录已用链头保存的前驱锚点验证）"
        } else {
            "链完整：${head.seq} 条链式记录"
        }
        val macProtected = chained.count { it.mac != null }
        if (head.mac == null) {
            if (requireMac) {
                return AuditChainVerification(false, "设备已启用审计 MAC，但链头缺少设备 MAC（可能被降级、回滚或链头被替换）", lines.size, chained.size, head.seq, head.head, macProtected, false, head.macFromSeq)
            }
            if (chained.any { it.mac != null }) {
                return AuditChainVerification(false, "链头缺少 MAC 状态但日志包含设备 MAC 字段（链头可能被替换）", lines.size, chained.size, head.seq, head.head, macProtected, false, head.macFromSeq)
            }
            return AuditChainVerification(true, "$baseNote；设备 MAC 尚未启用（仅哈希链）", lines.size, chained.size, head.seq, head.head, 0, false, null)
        }
        val macFrom = head.macFromSeq ?: return AuditChainVerification(false, "链头 MAC 状态不完整（缺少 macFromSeq）", lines.size, chained.size, head.seq, head.head, macProtected, false, null)
        for (entry in chained) {
            if (entry.seq >= macFrom && entry.mac == null) {
                return AuditChainVerification(false, "第 ${entry.index + 1} 行（seq=${entry.seq}）缺少设备 MAC（可能被剥离，或为未启用 MAC 的旧记录）", lines.size, chained.size, head.seq, head.head, macProtected, false, macFrom)
            }
        }
        val lastEntry = chained.last()
        if (lastEntry.mac != head.mac) {
            return AuditChainVerification(false, "日志末尾设备 MAC 与链头不一致（尾部被截断、替换或链头被改写）", lines.size, chained.size, head.seq, head.head, macProtected, false, macFrom)
        }
        if (signer != null) {
            for (entry in chained) {
                val entryMac = entry.mac ?: continue
                val expected = signer.macHex(macMessage(entry.seq, entry.chain))?.lowercase()
                if (expected == null || !constantTimeEquals(expected, entryMac)) {
                    return AuditChainVerification(false, "第 ${entry.index + 1} 行（seq=${entry.seq}）设备 MAC 校验失败（日志/链头可能被 root 重算，或来自其它设备/密钥）", lines.size, chained.size, head.seq, head.head, macProtected, false, macFrom)
                }
            }
            return AuditChainVerification(true, "$baseNote；设备 MAC 校验通过（$macProtected 条）", lines.size, chained.size, head.seq, head.head, macProtected, true, macFrom)
        }
        return AuditChainVerification(true, "$baseNote；设备 MAC 结构完整（$macProtected 条；本环境未提供设备密钥，未做 HMAC 校验）", lines.size, chained.size, head.seq, head.head, macProtected, false, macFrom)
    }

    private fun parseChainEntries(text: String, indexOffset: Int): List<ChainEntry> {
        val out = ArrayList<ChainEntry>()
        for ((i, line) in text.split('\n').withIndex()) {
            if (line.isEmpty()) continue
            val match = CHAIN_FIELD.find(line) ?: continue
            val seq = match.groupValues[1].toLongOrNull() ?: continue
            out.add(ChainEntry(indexOffset + i, line.substring(0, match.range.first), seq, match.groupValues[2], match.groupValues[3].takeIf { it.isNotEmpty() }))
        }
        return out
    }

    /** Hash of the chained record immediately before [seq] in [allText]; GENESIS when [seq] == 1. */
    private fun predecessorHash(allText: String, seq: Long): String {
        if (seq <= 1L) return CHAIN_GENESIS
        val entries = parseChainEntries(allText, 0)
        return entries.lastOrNull { it.seq == seq - 1L }?.chain ?: CHAIN_GENESIS
    }

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    internal fun macMessage(seq: Long, chain: String): String = "$MAC_CONTEXT|seq=$seq|chain=$chain"

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    private fun readHead(chainFile: File): HeadState? {
        try {
            if (!chainFile.isFile) return null
            val values = HashMap<String, String>()
            for (line in chainFile.readLines(Charsets.UTF_8)) {
                val i = line.indexOf('=')
                if (i > 0) values[line.substring(0, i).trimStart('\uFEFF')] = line.substring(i + 1)
            }
            val seq = values["seq"]?.toLongOrNull() ?: return null
            val oldestSeq = values["oldestSeq"]?.toLongOrNull() ?: return null
            val oldestPrev = values["oldestPrev"] ?: return null
            val head = values["head"]?.lowercase() ?: return null
            if (seq < 1L || oldestSeq < 1L || oldestSeq > seq) return null
            if (oldestPrev != CHAIN_GENESIS && !HEAD_FIELDS.matches(oldestPrev.lowercase())) return null
            if (!HEAD_FIELDS.matches(head)) return null
            val normalizedPrev = if (oldestPrev == CHAIN_GENESIS) CHAIN_GENESIS else oldestPrev.lowercase()
            val macRaw = values["mac"]?.lowercase()
            val macFromRaw = values["macFromSeq"]?.toLongOrNull()
            if (macRaw != null || values.containsKey("macFromSeq")) {
                if (macRaw == null || !HEAD_FIELDS.matches(macRaw) || macFromRaw == null || macFromRaw < 1L || macFromRaw > seq) return null
                return HeadState(seq, oldestSeq, normalizedPrev, head, macRaw, macFromRaw)
            }
            return HeadState(seq, oldestSeq, normalizedPrev, head)
        } catch (_: Throwable) {
            return null
        }
    }

    private fun writeHead(chainFile: File, state: HeadState) {
        val parent = chainFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val macLines = if (state.mac != null && state.macFromSeq != null) "mac=${state.mac}\nmacFromSeq=${state.macFromSeq}\n" else ""
        val content = "seq=${state.seq}\noldestSeq=${state.oldestSeq}\noldestPrev=${state.oldestPrev}\nhead=${state.head}\n$macLines"
        val temp = File(parent, "${chainFile.name}.tmp")
        temp.writeText(content, Charsets.UTF_8)
        harden(temp)
        if (!temp.renameTo(chainFile)) {
            temp.delete()
            chainFile.writeText(content, Charsets.UTF_8)
        }
        harden(chainFile)
    }

    private fun harden(file: File) {
        file.setReadable(false, false); file.setReadable(true, true)
        file.setWritable(false, false); file.setWritable(true, true)
    }
}
