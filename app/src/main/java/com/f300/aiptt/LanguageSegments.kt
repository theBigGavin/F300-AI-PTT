package com.f300.aiptt

import android.content.Context
import java.util.Locale

/** Splits mixed Chinese/English text so Matcha handles Chinese and Piper handles English. */
internal object LanguageSegments {
    data class Segment(val text: String, val english: Boolean)

    fun split(text: String): List<Segment> {
        val result = mutableListOf<Segment>()
        val current = StringBuilder()
        var currentEnglish: Boolean? = null
        fun flush() {
            val trimmed = current.toString().trim()
            if (trimmed.isNotEmpty()) {
                val english = currentEnglish ?: false
                if (english && trimmed.none { it.isAsciiLetterOrDigit() }) {
                    // Punctuation-only ASCII fragments are not spoken by Piper.
                } else result.add(Segment(trimmed, english))
            }
            current.clear()
            currentEnglish = null
        }
        for (character in text) {
            val english = character.code in 0x20..0x7e
            if (currentEnglish != null && currentEnglish != english) flush()
            currentEnglish = english
            current.append(character)
        }
        flush()
        return result
    }

    /**
     * English TTS is generated per short utterance so the first sentence can start playing while
     * later sentences are still synthesized. Long unpunctuated text is bounded by maxChars.
     */
    fun splitEnglish(text: String, maxChars: Int = 160): List<String> {
        require(maxChars >= 24)
        val sentences = mutableListOf<String>()
        val current = StringBuilder()
        fun flush() {
            val value = current.toString().trim()
            if (value.isNotEmpty()) sentences.add(value)
            current.clear()
        }
        for ((index, character) in text.withIndex()) {
            current.append(character)
            if (character in ".!?;") {
                val next = text.getOrNull(index + 1)
                if (next == null || next.isWhitespace() || next == '"' || next == '\'') flush()
            }
        }
        flush()
        val bounded = mutableListOf<String>()
        for (sentence in sentences) {
            var remaining = sentence
            while (remaining.length > maxChars) {
                var cut = remaining.lastIndexOf(' ', maxChars)
                if (cut < maxChars / 2) cut = remaining.lastIndexOf(',', maxChars)
                if (cut < maxChars / 2) cut = maxChars
                val piece = remaining.substring(0, cut).trim()
                if (piece.isNotEmpty()) bounded.add(piece)
                remaining = remaining.substring(cut).trim()
            }
            if (remaining.isNotEmpty()) bounded.add(remaining)
        }
        return bounded
    }

    private fun Char.isAsciiLetterOrDigit(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
}

/** Offline English frontend: lexicon lookup produces Piper token strings without network/espeak. */
internal class PiperEnglishFrontend(context: Context) {
    private val app = context.applicationContext
    private val vocabulary: Map<String, Int> by lazy {
        app.assets.open("models/tts-piper-en/tokens.txt").bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.filter { it.isNotEmpty() }.associate { line ->
                val split = line.lastIndexOf(' ')
                line.substring(0, split) to line.substring(split + 1).toInt()
            }
        }
    }
    private val lexicon: Map<String, String> by lazy {
        val map = HashMap<String, String>(180_000)
        app.assets.open("models/tts-piper-en/english_lexicon.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { line ->
                val separator = line.indexOf('\t')
                if (separator > 0 && separator < line.lastIndex) {
                    map[line.substring(0, separator)] = line.substring(separator + 1)
                }
            }
        }
        map
    }

    /** Forces both token table and compact lexicon into RAM ahead of the first English reply. */
    fun warmUp(): Int {
        val count = lexicon.size
        tokenize("Hello Agent WiFi English AI")
        return count
    }

    fun tokenize(text: String): List<String> {
        val result = mutableListOf<String>()
        val word = StringBuilder()
        fun flushWord() {
            if (word.isEmpty()) return
            if (result.isNotEmpty() && result.last() != " ") result.add(" ")
            appendWord(word.toString().lowercase(Locale.US), result, 0)
            word.clear()
        }
        for (character in text.trim()) {
            when {
                character.isLetterOrDigit() || character == '\'' || character == '-' -> word.append(character)
                else -> {
                    flushWord()
                    val token = character.toString()
                    if (token in vocabulary) result.add(token)
                }
            }
        }
        flushWord()
        while (result.isNotEmpty() && result.last() == " ") result.removeAt(result.lastIndex)
        return result
    }

    private fun appendWord(word: String, out: MutableList<String>, depth: Int) {
        if (word.isEmpty() || depth > 4) return
        lexicon[word]?.let { phones ->
            for (character in phones) out.add(character.toString())
            return
        }
        if (word.contains('-')) {
            word.split('-').filter { it.isNotEmpty() }.forEachIndexed { index, part ->
                if (index > 0) out.add(" ")
                appendWord(part, out, depth + 1)
            }
            return
        }
        val letters = word.filter { it in 'a'..'z' }
        val digits = word.filter { it in '0'..'9' }
        if (digits.isNotEmpty()) {
            for (letter in letters) appendWord(letter.toString(), out, depth + 1)
            val value = digits.toLongOrNull()
            if (value != null) appendWord(numberToWords(value).lowercase(Locale.US), out, depth + 1)
            else for (digit in digits) appendWord(digit.toString(), out, depth + 1)
        } else {
            for (letter in letters) appendWord(letter.toString(), out, depth + 1)
        }
    }

    private fun numberToWords(value: Long): String {
        if (value == 0L) return "zero"
        val ones = arrayOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
        val tens = arrayOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
        fun under1000(n: Int): String = when {
            n < 20 -> ones[n]
            n < 100 -> tens[n / 10] + if (n % 10 != 0) " " + ones[n % 10] else ""
            else -> ones[n / 100] + " hundred" + if (n % 100 != 0) " " + under1000(n % 100) else ""
        }
        val scales = listOf(1_000_000_000L to "billion", 1_000_000L to "million", 1_000L to "thousand")
        var remaining = value
        val parts = mutableListOf<String>()
        for ((scale, name) in scales) {
            if (remaining >= scale) {
                parts.add(under1000((remaining / scale).toInt()) + " " + name)
                remaining %= scale
            }
        }
        if (remaining > 0) parts.add(under1000(remaining.toInt()))
        return parts.joinToString(" ")
    }
}
