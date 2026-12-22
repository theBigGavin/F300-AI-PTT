package com.f300.aiptt

/**
 * Preview scheduling policy for offline Paraformer partial decoding.
 *
 * The old policy waited `max(1600 ms, previousDecodeMs)` between previews. Measured on the F300,
 * that delayed the first real text to ~3 s and spaced later updates 2.8-4.2 s apart even though the
 * offline decode itself is the only heavy step. The new policy is demand-driven:
 *  - do not call the engine before there is enough audio to decode (avoids empty round trips);
 *  - start the first preview as soon as [FIRST_DECODE_AUDIO_MS] of audio exists;
 *  - after a preview completes, start the next one as soon as at least [MIN_GROWTH_AUDIO_MS] of new
 *    audio has arrived (plus a tiny yield [POST_DECODE_YIELD_MS] so the queued append backlog drains
 *    first). No artificial idle equal to the decode duration: the next preview is bounded only by
 *    the decoder itself, so corrections appear as soon as the engine can produce them.
 *
 * The single ASR executor serialises append/decode, so [shouldStartPreview] is called on the
 * executor thread after each appended chunk; `sinceLastDecodeMs` is measured on the same monotonic
 * elapsedRealtime clock.
 */
internal object AsrPreviewPacing {
    const val FIRST_DECODE_AUDIO_MS = 300L
    const val MIN_GROWTH_AUDIO_MS = 180L
    const val POST_DECODE_YIELD_MS = 16L

    fun shouldStartPreview(
        audioMs: Long,
        lastDecodedAudioMs: Long,
        sinceLastDecodeMs: Long,
        hasPreviewed: Boolean,
    ): Boolean {
        if (audioMs < FIRST_DECODE_AUDIO_MS) return false
        if (!hasPreviewed) return true
        if (audioMs - lastDecodedAudioMs < MIN_GROWTH_AUDIO_MS) return false
        return sinceLastDecodeMs >= POST_DECODE_YIELD_MS
    }
}
