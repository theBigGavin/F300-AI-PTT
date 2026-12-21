package com.f300.aiptt

import android.content.Context

/**
 * Rewrites the community Matcha zh-en English frontend to the author's published gruut/Kokoro
 * token convention. The bundled native sherpa zh-en lexicon path does not faithfully feed this
 * model; direct pretokenized tests on F300 read "Hello, this is the offline English test."
 * correctly. This class produces the same one-dimensional token array as the reference script's
 * phonemize_espeak + convert_to_gruut_en_us_strict + vocab lookup, without touching native code.
 */
internal class MatchaOfficialEnglishFrontend(context: Context) {
    private val app = context.applicationContext
    private val tokenSet: Set<String> by lazy {
        app.assets.open("models/tts-matcha/tokens.txt").bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.mapNotNull { line -> if (line.isBlank()) null else line.substring(0, line.lastIndexOf(' ')).trim() }.toHashSet()
        }
    }
    private val pronunciations: Map<String, String> by lazy {
        val map = HashMap<String, String>(180_000)
        app.assets.open("models/tts-matcha/lexicon-en-us.matcha.txt").bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                if (line.startsWith("#")) continue
                val sep = line.indexOf("||")
                if (sep < 0) continue
                val word = line.substring(0, sep).trim().lowercase()
                val phones = line.substring(sep + 2).trim()
                if (word.isNotEmpty() && phones.isNotEmpty()) map[word] = phones
            }
        }
        map
    }

    /**
     * Returns official gruut tokens including the ID-1 word-boundary space entries, or null when
     * input contains a word/symbol not covered by the verified lexicon (caller falls back rather
     * than silently dropping OOV as native sherpa did).
     */
    fun tokenize(text: String): Array<String>? {
        val tokens = tokenSet
        val result = ArrayList<String>(text.length * 2)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isWhitespace()) {
                while (i < text.length && text[i].isWhitespace()) { result.add(" "); i++ }
                continue
            }
            if (c in 'A'..'Z' || c in 'a'..'z') {
                val start = i
                while (i < text.length && (text[i] in 'A'..'Z' || text[i] in 'a'..'z')) i++
                val word = text.substring(start, i).lowercase()
                val phones = pronunciations[word] ?: return null
                for (p in phones.split(' ')) {
                    if (p.isEmpty()) continue
                    if (p !in tokens) return null
                    result.add(p)
                }
                continue
            }
            // Punctuation and other single symbols must exist in the official vocabulary.
            val symbol = c.toString()
            if (symbol == "，" || symbol == "。" || symbol == "！" || symbol == "？") return null
            if (symbol !in tokens) return null
            result.add(symbol)
            i++
        }
        return if (result.isEmpty()) null else result.toTypedArray()
    }

    /** Refuse numeric/model codes such as F300 until an official-compatible text normalizer exists. */
    fun canHandle(text: String): Boolean = text.none { it.isDigit() } && tokenize(text) != null
}
