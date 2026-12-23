package com.f300.aiptt

import android.content.Context
import java.util.Locale

private val DIGIT_WORDS: Array<String> = arrayOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")

/** Splits mixed Chinese/English text so Matcha handles Chinese and Piper handles English. */
internal object LanguageSegments {
    data class Segment(val text: String, val english: Boolean)

    /**
     * Expands phone/ID-like digit runs (>=7 digits, or multi-digit with a leading zero) into
     * spoken English digit groups separated by sentence breaks, e.g.
     * `13800138000` -> `one three eight. zero zero one three. eight zero zero zero.`
     *
     * The breaks matter: the low-quality Piper English voice runs a bare digit sequence together
     * and ASR only catches the first one or two digits. Periods let [splitEnglish] synthesize each
     * group as its own short utterance (Round 107 probe: with periods all 11 digits were
     * transcribed correctly; commas alone were not enough). Short numbers are left untouched so
     * dates/percentages/quantities keep their normal cardinal reading.
     */
    fun expandPhoneNumbers(text: String): String {
        if (text.none { it in '0'..'9' }) return text
        val out = StringBuilder(text.length + 48)
        var index = 0
        while (index < text.length) {
            val character = text[index]
            if (character !in '0'..'9') {
                out.append(character)
                index++
                continue
            }
            // Grouped phone formats ("138-0013-8000", "138 0013 8000", "400-830-9418",
            // "0755-12345678") must be handled as one phone number before single digit runs.
            val grouped = matchFormattedPhone(text, index)
            if (grouped != null) {
                appendPhoneGroups(out, grouped.second)
                index = grouped.first
                continue
            }
            var end = index + 1
            while (end < text.length && text[end] in '0'..'9') end++
            val digits = text.substring(index, end)
            if (isPhoneLikeDigits(digits)) {
                appendPhoneGroups(out, digits)
            } else {
                out.append(digits)
            }
            index = end
        }
        return out.toString()
    }

    /**
     * Matches a phone-like sequence of 2–4 digit groups joined by a single hyphen or space, e.g.
     * 138-0013-8000, 138 0013 8000, 400-830-9418, 0755-12345678, 555-1234. Returns (endIndex, allDigits)
     * or null. Date/range shapes such as 2026-12-23 (4-2-2) and 3-4 are deliberately not matched.
     */
    private fun matchFormattedPhone(text: String, start: Int): Pair<Int, String>? {
        val sizes = ArrayList<Int>()
        val digits = StringBuilder()
        var cursor = start
        while (true) {
            var end = cursor
            while (end < text.length && text[end] in '0'..'9') end++
            if (end == cursor) break
            sizes.add(end - cursor)
            digits.append(text, cursor, end)
            cursor = end
            if (sizes.size >= 4 || cursor + 1 >= text.length) break
            val separator = text[cursor]
            if ((separator != '-' && separator != ' ') || text[cursor + 1] !in '0'..'9') break
            cursor += 1
        }
        if (sizes.size < 2) return null
        val shapeAllowed = when (digits.length) {
            7 -> sizes == listOf(3, 4) || sizes == listOf(4, 3)
            8 -> sizes == listOf(4, 4)
            10 -> sizes == listOf(3, 3, 4) || sizes == listOf(3, 4, 3) || sizes == listOf(4, 3, 3)
            11 -> sizes == listOf(3, 4, 4) || sizes == listOf(3, 3, 5) || sizes == listOf(4, 4, 3) ||
                sizes == listOf(3, 8) || sizes == listOf(4, 7) || sizes == listOf(1, 3, 3, 4)
            12 -> sizes == listOf(4, 8) || sizes == listOf(4, 4, 4)
            else -> false
        }
        return if (shapeAllowed) cursor to digits.toString() else null
    }

    private fun appendPhoneGroups(out: StringBuilder, digits: String) {
        // A phone number directly after a word ("call 138...") was only fully recognized
        // when the first group started a new utterance too (Round 108: "call. one three
        // eight. ..." -> "…or call 138-0013-8000"; without the break small.en dropped an 8).
        // Put a sentence break after the preceding ASCII word/letter, keeping the pause.
        var trimmed = out.length
        while (trimmed > 0 && out[trimmed - 1] == ' ') trimmed--
        val previous = if (trimmed > 0) out[trimmed - 1] else null
        if (previous != null && (previous in 'a'..'z' || previous in 'A'..'Z' || previous in '0'..'9')) {
            out.setLength(trimmed)
            out.append(". ")
        }
        out.append(spokenDigitGroups(digits))
    }

    private fun isPhoneLikeDigits(digits: String): Boolean =
        digits.length >= 7 || (digits.length > 1 && digits[0] == '0')

    private fun spokenDigitGroups(digits: String): String {
        val sizes: List<Int> = when (digits.length) {
            11 -> listOf(3, 4, 4)
            10 -> listOf(3, 3, 4)
            12 -> listOf(4, 4, 4)
            8 -> listOf(4, 4)
            7 -> listOf(3, 4)
            9 -> listOf(3, 3, 3)
            else -> if (digits.length <= 4) listOf(digits.length) else digits.chunked(3).map { it.length }
        }
        val groups = ArrayList<String>(sizes.size)
        var offset = 0
        for (size in sizes) {
            val words = digits.substring(offset, offset + size).map { DIGIT_WORDS[it - '0'] }
            groups.add(words.joinToString(" "))
            offset += size
        }
        return groups.joinToString(". ") + "."
    }

    fun split(text: String): List<Segment> {
        // First isolate runs of printable ASCII. A run is English only when it actually contains
        // an English letter. Digits, percentages, signs and ASCII punctuation inside Chinese are
        // neutral: they stay with the surrounding Chinese so Matcha's frontend reads "1949年"
        // or "22%" correctly. Treating them as ASCII/English used to send every number in a
        // Chinese document to Piper as a separate English utterance (hundreds of tiny calls).
        val raw = mutableListOf<Pair<String, Boolean>>()
        val run = StringBuilder()
        var runAscii: Boolean? = null
        fun flushRun() {
            if (run.isNotEmpty()) raw.add(run.toString() to (runAscii == true))
            run.clear()
            runAscii = null
        }
        for (character in text) {
            val asciiPrintable = character.code in 0x20..0x7e
            if (runAscii != null && runAscii != asciiPrintable) flushRun()
            runAscii = asciiPrintable
            run.append(character)
        }
        flushRun()

        val result = mutableListOf<Segment>()
        val current = StringBuilder()
        var currentEnglish: Boolean? = null
        fun flush() {
            val trimmed = current.toString().trim()
            if (trimmed.isNotEmpty()) {
                val english = currentEnglish ?: false
                result.add(Segment(trimmed, english))
            }
            current.clear()
            currentEnglish = null
        }
        for ((rawText, rawAscii) in raw) {
            // An ASCII run without letters (digits, %, $, /, comma, spaces...) is neutral and is
            // merged into the current Chinese segment. English sentences keep their digits and
            // punctuation because their whole run also contains letters.
            // Isolated single capital letters or letter+digit codes embedded in Chinese
            // ("C区", "E1地区", "5G网络", "X光") are not English utterances. Requiring lowercase
            // or at least two Latin letters keeps real words/acronyms (AI, API, App, Wi-Fi) on
            // Piper while leaving these codes with the Chinese sentence and avoiding a spurious
            // mixed-language serial pipeline for a Chinese news article containing "E1".
            val letters = rawText.filter { it.isAsciiLetter() }
            val english = rawAscii && (letters.any { it in 'a'..'z' } || letters.length >= 2)
            if (currentEnglish != null && currentEnglish != english) flush()
            currentEnglish = english
            current.append(rawText)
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

    /**
     * Piper pays a full VITS encoder/flow/decoder pass per call. Keep short complete replies in
     * one pass; for long replies still emit the first sentence alone for response latency, then
     * batch following sentences up to maxChars to amortize per-pass fixed overhead.
     */
    fun splitEnglishBatched(text: String, maxChars: Int = 160): List<String> {
        val sentences = splitEnglish(text, maxChars)
        if (sentences.size <= 1) return sentences
        if (sentences.sumOf { it.length } + sentences.size - 1 <= maxChars) return listOf(sentences.joinToString(" "))
        val result = ArrayList<String>()
        result.add(sentences[0])
        val batch = StringBuilder()
        fun flush() {
            if (batch.isNotEmpty()) { result.add(batch.toString()); batch.clear() }
        }
        for (i in 1 until sentences.size) {
            val s = sentences[i]
            if (batch.isNotEmpty() && batch.length + 1 + s.length > maxChars) flush()
            if (batch.isNotEmpty()) batch.append(' ')
            batch.append(s)
        }
        flush()
        return result
    }

    /**
     * Long Chinese documents stay on Matcha's merged-sentence path only when short: one giant
     * request makes the first chunk wait for the whole acoustic pass (13-18 s on the A7).
     * For long text keep a short first window (quick first audio) then bounded sentence windows
     * (throughput, bounded memory). Short replies/known multi-sentence phrases are unchanged.
     */
    fun splitChinese(text: String, maxChars: Int = 240, firstMaxChars: Int = 12, threshold: Int = 180): List<String> {
        require(maxChars >= 40 && firstMaxChars >= 6 && firstMaxChars <= maxChars && threshold >= firstMaxChars)
        val trimmed = text.trim()
        if (trimmed.length <= threshold) return if (trimmed.isEmpty()) emptyList() else listOf(trimmed)
        val sentences = mutableListOf<String>()
        val current = StringBuilder()
        fun flushSentence() {
            val value = current.toString().trim()
            if (value.isNotEmpty()) sentences.add(value)
            current.clear()
        }
        for ((index, character) in trimmed.withIndex()) {
            current.append(character)
            if (character == '\n' || character in "。！？；") {
                flushSentence()
            } else if (character in "!?;") {
                val next = trimmed.getOrNull(index + 1)
                if (next == null || next.isWhitespace()) flushSentence()
            }
        }
        flushSentence()
        // For the very first audio, allow the opener to end at a comma/colon inside the first
        // sentence. A 58-char first window still took ~9 s; a natural ~16-28 char clause brings
        // first audio down toward the short-sentence latency while keeping a clean pause boundary.
        if (sentences.isNotEmpty() && sentences[0].length > firstMaxChars) {
            val first = sentences[0]
            val cut = first.lastIndexOfAny(charArrayOf('，', '、', '：', ',', ':', '；', ';'), firstMaxChars - 1)
            val haveClause = cut >= 2
            val stop = if (haveClause) cut + 1 else minOf(firstMaxChars, first.length)
            if (haveClause || first.length > firstMaxChars) {
                val head = first.substring(0, stop).trim()
                val tail = first.substring(stop).trim()
                sentences.removeAt(0)
                if (tail.isNotEmpty()) sentences.add(0, tail)
                if (head.isNotEmpty()) sentences.add(0, head)
            }
        }
        // During the warm-up prefix use clause-sized units (comma/colon/semicolon), not whole
        // sentences: a 28-char remainder sentence still costs ~5.3 s and leaves a multi-second
        // gap after the 1.2 s opener. Short clauses let the next real block arrive while the
        // opener is still playing; after the prefix switch back to sentence units for throughput.
        val fineChars = maxOf(120, firstMaxChars * 10)
        val units = mutableListOf<String>()
        var consumedForWarmup = 0
        for (sentence in sentences) {
            if (consumedForWarmup < fineChars) {
                val clause = StringBuilder()
                for (character in sentence) {
                    clause.append(character)
                    if (character in "，、：,:；;") {
                        val part = clause.toString().trim()
                        if (part.isNotEmpty()) units.add(part)
                        clause.clear()
                    }
                }
                val tailPart = clause.toString().trim()
                if (tailPart.isNotEmpty()) units.add(tailPart)
                consumedForWarmup += sentence.length
            } else {
                units.add(sentence)
                consumedForWarmup += sentence.length
            }
        }
        // Bound an unusually long sentence/clause at a clause mark near the limit, else hard-cut.
        val bounded = mutableListOf<String>()
        for (sentence in units) {
            var remaining = sentence
            while (remaining.length > maxChars) {
                var cut = remaining.lastIndexOfAny(charArrayOf('，', ',', '、', '：', ':'), maxChars)
                if (cut < maxChars / 2) cut = maxChars
                val piece = remaining.substring(0, cut).trim()
                if (piece.isNotEmpty()) bounded.add(piece)
                remaining = remaining.substring(cut).trim()
            }
            if (remaining.isNotEmpty()) bounded.add(remaining)
        }
        val result = mutableListOf<String>()
        val batch = StringBuilder()
        // Progressive warm-up instead of a fixed tiny opener followed by a 240-char cliff.
        // Early real blocks grow geometrically so playback can start on a small opener while the
        // next, slightly longer block is already being synthesized; once the stream is warm the
        // planner reaches the high-throughput full window (RTF<1).
        val ramp = listOf(firstMaxChars, maxOf(firstMaxChars, 24), maxOf(firstMaxChars, 48),
            maxOf(firstMaxChars, 96), maxOf(firstMaxChars, 160), maxChars)
            .filter { it <= maxChars }.distinct().sorted()
        var level = 0
        fun flushBatch() {
            val value = batch.toString().trim()
            if (value.isNotEmpty()) {
                result.add(value)
                if (result.size > 1 && level < ramp.lastIndex) level++
            }
            batch.clear()
        }
        for (sentence in bounded) {
            val target = ramp[level]
            if (batch.isNotEmpty() && batch.length + sentence.length > target) flushBatch()
            batch.append(sentence)
            if (batch.length >= ramp[level]) flushBatch()
        }
        flushBatch()
        return result
    }

    private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'
}

/**
 * Pure lexicon tokenizer for the offline Piper English frontend. Kept free of Android types so
 * number/OOV handling can be unit-tested on the JVM.
 */
internal class PiperEnglishTokenizer(
    private val vocabulary: Set<String>,
    private val lexicon: Map<String, String>,
) {
    fun tokenize(text: String): List<String> {
        val result = mutableListOf<String>()
        val word = StringBuilder()
        fun flushWord() {
            if (word.isEmpty()) return
            if (result.isNotEmpty() && result.last() != " ") result.add(" ")
            appendWord(word.toString().lowercase(Locale.US), result, 0)
            word.clear()
        }
        // Smart apostrophes from model replies must behave like ASCII apostrophes inside words;
        // otherwise "don’t" becomes two fragments ("don" + letter "t") and is mispronounced.
        val normalized = text.trim().replace('\u2019', '\'').replace('\u2018', '\'')
        for (character in normalized) {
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
        // A few extremely common words are missing from the compact lexicon. Without an override
        // the fallback spells them letter by letter ("or" -> "oh-ar").
        OVERRIDES[word]?.let { phones ->
            for (character in phones) out.add(character.toString())
            return
        }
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
            // Phone numbers, account/ID numbers and leading-zero codes are read digit by digit.
            // Reading an 11-digit phone number as "thirteen billion ..." was unintelligible on
            // the low-quality Piper English voice (Round 106 production probe: "call 13800138000"
            // was transcribed as "call 13-duh-uh..." / "call 13."). Short numbers keep cardinal words.
            val phoneLike = digits.length >= 7 || (digits.length > 1 && digits[0] == '0')
            if (phoneLike) {
                // Group long runs with short comma pauses (3-4-4 for 11-digit mobile numbers,
                // 4-4 for 8-digit numbers, 3-4 for 7-digit numbers, groups of three otherwise).
                // Without pauses the low-quality Piper voice runs the digits together and ASR
                // only reliably catches the first one or two (Round 106).
                val pauseAfter: Set<Int> = when {
                    digits.length == 11 -> setOf(3, 7)
                    digits.length == 8 -> setOf(4)
                    digits.length == 7 -> setOf(3)
                    digits.length > 4 -> (3 until digits.length step 3).toSet()
                    else -> emptySet()
                }
                for ((index, digit) in digits.withIndex()) {
                    appendWord(DIGIT_WORDS[digit - '0'], out, depth + 1)
                    val position = index + 1
                    if (position in pauseAfter) {
                        out.add(",")
                        out.add(" ")
                    } else if (position < digits.length) {
                        out.add(" ")
                    }
                }
            } else if (value != null) {
                // numberToWords returns a phrase, not one lexicon entry. Split it so each word is
                // looked up normally; previously the whole phrase fell into the letter-by-letter
                // fallback ("45" became "ef-oh-ar-tee-why-ef-eye-vee-ee").
                for ((index, part) in numberToWords(value).lowercase(Locale.US).split(' ').withIndex()) {
                    if (index > 0) out.add(" ")
                    appendWord(part, out, depth + 1)
                }
            } else {
                for (digit in digits) appendWord(digit.toString(), out, depth + 1)
            }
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

    private companion object {
        /** Lexicon gaps with stable pronunciations (espeak IPA). */
        val OVERRIDES: Map<String, String> = mapOf("or" to "ˈɔːɹ")
    }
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
    private val tokenizer: PiperEnglishTokenizer by lazy { PiperEnglishTokenizer(vocabulary.keys, lexicon) }

    /** Forces both token table and compact lexicon into RAM ahead of the first English reply. */
    fun warmUp(): Int {
        val count = lexicon.size
        tokenize("Hello Agent WiFi English AI")
        return count
    }

    fun tokenize(text: String): List<String> = tokenizer.tokenize(text)

    /**
     * Maps the compact frontend's token strings to the exact Piper phoneme-ID stream consumed by
     * the direct ORT candidate: BOS, PAD, token/PAD pairs, EOS. The production sherpa path keeps
     * using the token strings directly; only the opt-in streaming candidate needs integer IDs.
     */
    fun phonemeIds(tokens: List<String>): IntArray {
        val bos = vocabulary["^"] ?: error("Piper vocabulary is missing BOS")
        val pad = vocabulary["_"] ?: error("Piper vocabulary is missing PAD")
        val eos = vocabulary["$"] ?: error("Piper vocabulary is missing EOS")
        val ids = ArrayList<Int>(tokens.size * 2 + 3)
        ids.add(bos)
        ids.add(pad)
        for (token in tokens) {
            val id = vocabulary[token] ?: throw IllegalArgumentException("token missing from vocabulary: $token")
            ids.add(id)
            ids.add(pad)
        }
        ids.add(eos)
        return ids.toIntArray()
    }
}
