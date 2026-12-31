package com.f300.aiptt

/**
 * R204: split a finished assistant reply into short speakable synthesis requests so the first
 * clause can start playing while later clauses are still being synthesized. Splits only at
 * natural punctuation when possible and never inside ASCII words, decimals or URLs.
 */
internal object LowLatencySpeechSegments {
    private const val NATURAL = "，。！？；：,.!?;:\n"
    private val atomic = Regex("[A-Za-z0-9][A-Za-z0-9._%+/:#-]*")
    fun split(text: String, firstMax: Int = 14, nextMax: Int = 16): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        if (clean.length <= firstMax) return listOf(clean)
        val tokens = atomic.findAll(clean).map { it.range }.toList()
        val out = ArrayList<String>()
        var start = 0
        while (start < clean.length) {
            while (start < clean.length && clean[start].isWhitespace()) start++
            if (start >= clean.length) break
            val limit = if (out.isEmpty()) firstMax else nextMax
            var end = minOf(clean.length, start + limit)
            if (end < clean.length) {
                val token = tokens.firstOrNull { end > it.first && end < it.last + 1 }
                if (token != null) end = if (token.first > start) token.first else token.last + 1
            }
            if (end < clean.length && end <= start + limit) {
                // Avoid tiny prosodic fragments: their fixed synthesis overhead drains the
                // playback cushion. Keep segments near the target length; a short final tail is fine.
                val floor = start + if (out.isEmpty()) minOf(12, limit) else minOf(12, limit)
                for (i in end - 1 downTo floor.coerceAtMost(end - 1)) {
                    if (clean[i] in NATURAL) { end = i + 1; break }
                }
            }
            val piece = clean.substring(start, minOf(end, clean.length)).trim()
            if (piece.isNotEmpty()) out.add(piece)
            start = maxOf(end, start + 1)
        }
        return out
    }
}
