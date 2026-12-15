package com.f300.aiptt

/** Lossless language segmentation for the two on-device speech engines. */
object SpeechText {
    enum class Language { CHINESE, ENGLISH }
    data class Segment(val text: String, val language: Language)

    fun split(text: String): List<Segment> {
        if (text.isBlank()) return emptyList()
        val result = mutableListOf<Segment>()
        val current = StringBuilder()
        var language: Language? = null

        fun flush() {
            if (current.isBlank()) {
                current.clear()
                language = null
                return
            }
            val value = current.toString().trim()
            if (value.isNotEmpty()) {
                result.add(Segment(value, language ?: Language.CHINESE))
            }
            current.clear()
            language = null
        }

        for (character in text) {
            val nextLanguage = when {
                character in 'A'..'Z' || character in 'a'..'z' -> Language.ENGLISH
                character.isHan() -> Language.CHINESE
                // Digits and punctuation inherit their surrounding language. A pure
                // numeric Chinese reply therefore keeps the Chinese number rules.
                else -> null
            }
            if (nextLanguage != null && language != null && nextLanguage != language) flush()
            if (language == null && nextLanguage != null) language = nextLanguage
            current.append(character)
        }
        flush()
        return result
    }

    /** Sentence-sized work items allow synthesis of the next chunk during playback. */
    fun splitForPlayback(text: String, maxCharacters: Int = 48): List<Segment> {
        require(maxCharacters >= 16) { "播放分片长度至少为 16" }
        return split(text).flatMap { segment -> splitSegment(segment, maxCharacters) }
    }

    private fun splitSegment(segment: Segment, maxCharacters: Int): List<Segment> {
        val result = mutableListOf<Segment>()
        val current = StringBuilder()

        fun flush() {
            val value = current.toString().trim()
            if (value.isNotEmpty()) result.add(Segment(value, segment.language))
            current.clear()
        }

        for ((index, character) in segment.text.withIndex()) {
            current.append(character)
            val decimalPoint = character == '.' && index > 0 && index < segment.text.lastIndex &&
                segment.text[index - 1].isDigit() && segment.text[index + 1].isDigit()
            val sentenceEnd = character in SENTENCE_BREAKS || (character == '.' && !decimalPoint)
            val clauseEnd = character in CLAUSE_BREAKS && current.length >= MIN_CLAUSE_CHARACTERS
            val softLimit = current.length >= maxCharacters &&
                (character.isWhitespace() || character in CLAUSE_BREAKS)
            val hardLimit = current.length >= maxCharacters * 4 / 3
            // Chinese VITS already streams its own punctuation-delimited chunks. Splitting it here
            // would serialize separate native requests and starve playback at every sentence.
            val englishBoundary = segment.language == SpeechText.Language.ENGLISH &&
                (sentenceEnd || clauseEnd || softLimit)
            if (englishBoundary || hardLimit) flush()
        }
        flush()
        return result
    }

    private fun Char.isHan(): Boolean = when (Character.UnicodeScript.of(this.code)) {
        Character.UnicodeScript.HAN -> true
        else -> false
    }

    private val SENTENCE_BREAKS = setOf('。', '！', '？', '!', '?', '；', ';', '\n')
    private val CLAUSE_BREAKS = setOf('，', '。', '！', '？', '；', '：', ',', '.', '!', '?', ';', ':')
    private const val MIN_CLAUSE_CHARACTERS = 16
}
