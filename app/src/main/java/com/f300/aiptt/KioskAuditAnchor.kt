package com.f300.aiptt

import java.io.File

/**
 * Formats the audit-chain head for out-of-band anchoring. The Settings screen shows a short
 * fingerprint (8 hex prefix + 6 hex suffix) that an operator can record externally (ticket,
 * custody log, management system); the full 64-hex head is exposed in the accessibility
 * contentDescription for exact comparison. If the on-device log/chain is later rolled back or
 * replaced wholesale, the recorded fingerprint no longer matches the device's current head.
 */
internal object KioskAuditAnchor {
    private val HEX64 = Regex("^[0-9a-f]{64}$")
    const val EXPORT_FILE_NAME = "audit-anchor.json"

    fun shortHead(head: String?, prefix: Int = 8, suffix: Int = 6): String? {
        val h = head?.trim()?.lowercase() ?: return null
        if (!HEX64.matches(h)) return null
        if (prefix <= 0 || suffix <= 0 || prefix + suffix >= h.length) return null
        return h.take(prefix) + "…" + h.takeLast(suffix)
    }

    fun statusLine(
        ok: Boolean,
        reason: String,
        chainedLines: Int,
        macProtectedLines: Int,
        macVerified: Boolean,
        head: String?,
    ): String {
        if (!ok) return "审计完整性：异常 · $reason"
        val base = if (macVerified) {
            "审计完整性：正常 · $chainedLines 条链式记录，$macProtectedLines 条设备 MAC 校验通过"
        } else {
            "审计完整性：正常（仅哈希链）· $chainedLines 条链式记录；设备 MAC 尚未启用"
        }
        val short = shortHead(head) ?: return base
        return "$base · 链头 $short"
    }

    fun contentDescription(
        ok: Boolean,
        reason: String,
        head: String?,
        macFromSeq: Long?,
        chainedLines: Int,
        macProtectedLines: Int,
    ): String {
        if (!ok) return "Kiosk 审计完整性状态：异常 · $reason"
        val h = head?.trim()?.lowercase()
        val anchor = if (h != null && HEX64.matches(h)) "完整链头 $h" else "无链头"
        val mac = if (macFromSeq != null) "MAC 起始序号 $macFromSeq" else "MAC 尚未启用"
        return "Kiosk 审计完整性状态：正常 · $chainedLines 条链式记录，$macProtectedLines 条设备 MAC 校验通过 · $anchor · $mac"
    }

    /**
     * Machine-readable anchor export for external custody/collection (MDM, adb pull, ticket
     * attachment). It never exposes secrets; only a successfully verified head is exported, and an
     * abnormal verification is exported as ok=false with head=null so it can never look trustworthy.
     */
    fun exportJson(result: AuditChainVerification, exportedAt: Long): String {
        val head = if (result.ok) result.head?.trim()?.lowercase()?.takeIf { HEX64.matches(it) } else null
        val short = shortHead(head)
        val macFromSeq = if (result.ok) result.macFromSeq else null
        return buildString {
            append("{\n")
            append("  \"schema\": \"f300-audit-anchor/1\",\n")
            append("  \"ok\": ").append(result.ok).append(",\n")
            append("  \"reason\": ").append(jsonString(result.reason)).append(",\n")
            append("  \"totalLines\": ").append(result.totalLines).append(",\n")
            append("  \"chainedLines\": ").append(result.chainedLines).append(",\n")
            append("  \"seq\": ").append(result.seq?.toString() ?: "null").append(",\n")
            append("  \"head\": ").append(head?.let(::jsonString) ?: "null").append(",\n")
            append("  \"shortHead\": ").append(short?.let(::jsonString) ?: "null").append(",\n")
            append("  \"macProtectedLines\": ").append(result.macProtectedLines).append(",\n")
            append("  \"macVerified\": ").append(result.macVerified).append(",\n")
            append("  \"macFromSeq\": ").append(macFromSeq?.toString() ?: "null").append(",\n")
            append("  \"exportedAt\": ").append(exportedAt).append("\n")
            append("}\n")
        }
    }

    /** Writes [exportJson] via a temp file + rename so readers never see a partial anchor. */
    fun writeExport(file: File, result: AuditChainVerification, exportedAt: Long): Boolean {
        return try {
            val parent = file.parentFile ?: return false
            if (!parent.isDirectory && !parent.mkdirs()) return false
            val temp = File(parent, file.name + ".tmp")
            temp.writeText(exportJson(result, exportedAt), Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.delete()
                if (!temp.renameTo(file)) {
                    temp.delete()
                    return false
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun jsonString(value: String): String = buildString {
        append('"')
        for (character in value) {
            when (character) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (character.code < 0x20) append("\\u%04x".format(character.code)) else append(character)
            }
        }
        append('"')
    }
}
