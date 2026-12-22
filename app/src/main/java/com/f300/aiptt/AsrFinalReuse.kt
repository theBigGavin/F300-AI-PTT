package com.f300.aiptt

import kotlin.math.min
import kotlin.math.sqrt

/**
 * Decides whether the final decode can reuse the text of the latest completed preview.
 *
 * The offline Paraformer path trims leading/trailing silence and decodes the remaining audio. When
 * the audio captured after the preview snapshot is only trailing silence (or a short isolated
 * click), decoding the full final range would feed the same speech to the model again while the
 * user waits. The offline path would trim that trailing silence anyway, so the already-computed
 * preview text is reused and only the (fast) punctuation pass runs. If the un-decoded tail contains
 * sustained speech energy, or is implausibly long ([MAX_TAIL_MS]), the final decode runs normally on
 * the full range so no trailing words are lost. Continuous preview decoding is throughput-bound, so
 * the newest preview snapshot can lag real time by a few seconds while the user finishes a sentence
 * and falls silent; the energy gate, not a tiny length cap, decides whether that audio has words.
 */
internal object AsrFinalReuse {
    const val SAMPLE_RATE = 16_000
    const val MIN_PREVIEW_SAMPLES = SAMPLE_RATE * 30 / 100 // 300 ms, same as the preview floor
    const val MAX_TAIL_MS = 6_000L
    const val FRAME_SIZE = 320 // 20 ms at 16 kHz
    const val SPEECH_RMS = 0.012f
    const val MIN_SPEECH_FRAMES = 3 // 60 ms of sustained energy is treated as possible speech

    data class TailStats(val tailMs: Long, val rms: Float, val peakFrameRms: Float, val maxVoicedRunFrames: Int)

    fun tailStats(audio: FloatArray, previewedSamples: Int, finalSamples: Int): TailStats {
        val end = finalSamples.coerceAtMost(audio.size)
        val start = previewedSamples.coerceIn(0, end)
        val tail = end - start
        if (tail <= 0) return TailStats(0L, 0f, 0f, 0)
        var sumSquares = 0.0
        var peak = 0f
        var run = 0
        var maxRun = 0
        var position = start
        while (position < end) {
            val frameEnd = min(position + FRAME_SIZE, end)
            var frameSum = 0.0
            var count = 0
            for (index in position until frameEnd) {
                val value = audio[index]
                if (value.isFinite()) {
                    frameSum += (value * value).toDouble()
                    count++
                }
                sumSquares += if (value.isFinite()) (value * value).toDouble() else 0.0
            }
            val frameRms = if (count == 0) 0f else sqrt(frameSum / count).toFloat()
            if (frameRms > peak) peak = frameRms
            if (frameRms >= SPEECH_RMS) {
                run++
                if (run > maxRun) maxRun = run
            } else {
                run = 0
            }
            position = frameEnd
        }
        val rms = sqrt(sumSquares / tail).toFloat()
        return TailStats(tail * 1000L / SAMPLE_RATE, rms, peak, maxRun)
    }

    fun canReuseFinal(audio: FloatArray, previewedSamples: Int, finalSamples: Int): Boolean {
        if (finalSamples <= 0 || finalSamples > audio.size) return false
        if (previewedSamples < MIN_PREVIEW_SAMPLES || previewedSamples > finalSamples) return false
        val tail = finalSamples - previewedSamples
        if (tail == 0) return true
        if (tail > SAMPLE_RATE * MAX_TAIL_MS / 1000L) return false
        return tailStats(audio, previewedSamples, finalSamples).maxVoicedRunFrames < MIN_SPEECH_FRAMES
    }
}
