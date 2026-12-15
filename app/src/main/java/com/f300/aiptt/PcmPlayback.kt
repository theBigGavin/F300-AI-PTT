package com.f300.aiptt

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Converts synthesized floats to bounded PCM16 and removes hard segment edges. */
object PcmPlayback {
    private const val MAX_PEAK = 0.85f
    private const val MAX_SPEECH_RMS = 0.045f

    fun prepare(samples: FloatArray, sampleRate: Int): ShortArray {
        require(sampleRate > 0) { "无效采样率" }
        if (samples.isEmpty()) return ShortArray(0)
        var peak = 0f
        var sumSquares = 0.0
        for (sample in samples) {
            if (sample.isFinite()) {
                peak = maxOf(peak, abs(sample))
                sumSquares += sample * sample
            }
        }
        val rms = sqrt(sumSquares / samples.size).toFloat()
        val peakGain = if (peak > MAX_PEAK) MAX_PEAK / peak else 1f
        // Pico is substantially louder than the Chinese model. Attenuate loud segments
        // to a common listening level, but never amplify quiet Chinese synthesis/noise.
        val loudnessGain = if (rms > MAX_SPEECH_RMS) MAX_SPEECH_RMS / rms else 1f
        val gain = min(peakGain, loudnessGain)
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
