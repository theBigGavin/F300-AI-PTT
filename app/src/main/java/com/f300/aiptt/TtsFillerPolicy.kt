package com.f300.aiptt

/**
 * Pure policy for just-in-time cached filler phrases during long interactive TTS replies.
 * Only multi-sentence replies longer than 180 characters receive same-language fillers; short
 * greetings/evaluation prompts stay verbatim. Operators can disable fillers with
 * `fillerEnabled:false` in the private config without affecting real synthesis or playback.
 */
internal object TtsFillerPolicy {
    const val PREFIX_FILLER_MS = 3_000L
    const val ENGLISH_PREFIX_FILLER_MS = 4_800L
    const val LONG_REPLY_MIN_ITEMS = 2
    const val LONG_REPLY_MIN_CHARS = 180
    const val MAX_PREFIX_CLIPS = 5
    const val MAX_GAP_CLIPS = 4

    /** null means no filler language applies (mixed per-item English, or Chinese flagged English). */
    fun pacingLanguage(perItemLanguage: Boolean, isEnglish: Boolean, spokenEnglish: Boolean): String? = when {
        perItemLanguage -> null
        isEnglish -> "en"
        !spokenEnglish -> "zh"
        else -> null
    }

    fun longInteractiveReply(itemCount: Int, totalChars: Int): Boolean =
        itemCount >= LONG_REPLY_MIN_ITEMS && totalChars > LONG_REPLY_MIN_CHARS

    fun shouldInsert(enabled: Boolean, language: String?, itemCount: Int, totalChars: Int): Boolean =
        enabled && language != null && longInteractiveReply(itemCount, totalChars)

    fun initialFillerMs(language: String): Long =
        if (language == "en") ENGLISH_PREFIX_FILLER_MS else PREFIX_FILLER_MS
}
