package com.f300.aiptt

/**
 * Formats the audit-chain head for out-of-band anchoring. The Settings screen shows a short
 * fingerprint (8 hex prefix + 6 hex suffix) that an operator can record externally (ticket,
 * custody log, management system); the full 64-hex head is exposed in the accessibility
 * contentDescription for exact comparison. If the on-device log/chain is later rolled back or
 * replaced wholesale, the recorded fingerprint no longer matches the device's current head.
 */
internal object KioskAuditAnchor {
    private val HEX64 = Regex("^[0-9a-f]{64}$")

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
}
