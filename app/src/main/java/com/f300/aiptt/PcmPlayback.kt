package com.f300.aiptt

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Converts synthesized floats to bounded PCM16 and removes hard segment edges. */
object PcmPlayback {
    private const val MAX_PEAK = 0.85f

    fun prepare(samples: FloatArray, sampleRate: Int): ShortArray {
        require(sampleRate > 0) { "无效采样率" }
        if (samples.isEmpty()) return ShortArray(0)
        var peak = 0f
        for (sample in samples) {
            if (sample.isFinite()) peak = maxOf(peak, abs(sample))
        }
        // Matcha already has natural dynamics. Only limit actual clipping; never
        // normalize every sentence downward or amplify quiet speech and noise.
        val gain = if (peak > MAX_PEAK) MAX_PEAK / peak else 1f
        val fadeFrames = min(samples.size / 2, sampleRate * 6 / 1000)
        return ShortArray(samples.size) { index ->
            val edgeGain = when {
                fadeFrames == 0 -> 1f
                index < fadeFrames -> index.toFloat() / fadeFrames
                index >= samples.size - fadeFrames -> (samples.size - 1 - index).toFloat() / fadeFrames
                else -> 1f
            }
            val value = if (samples[index].isFinite()) samples[index] * gain * edgeGain else 0f
            (value.coerceIn(-MAX_PEAK, MAX_PEAK) * 32767f).roundToInt().toShort()
        }
    }
}
