package com.f300.aiptt

/**
 * Whole-request TTS budget. Short replies keep the historical 180 s guard; long replies need
 * enough time for synthesis plus real-time playback of the produced audio (the :tts Binder
 * callback blocks when the bounded playback pipeline is full). The budget grows linearly with
 * reply length and is capped so a dead service still times out.
 */
internal object TtsTimeout {
    const val BASE_MS = 180_000L
    const val OVERHEAD_MS = 90_000L
    const val PER_CHAR_MS = 350L
    const val MAX_MS = 900_000L

    fun forText(text: String): Long {
        val chars = text.trim().length
        return (OVERHEAD_MS + chars.toLong() * PER_CHAR_MS).coerceIn(BASE_MS, MAX_MS)
    }
}
