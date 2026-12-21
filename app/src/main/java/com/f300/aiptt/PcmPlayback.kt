package com.f300.aiptt

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Converts synthesized floats to bounded PCM16 with a smooth limiter and edge fades. */
object PcmPlayback {
    private const val KNEE = 0.70f
    private const val CEILING = 0.85f
    private const val RANGE = CEILING - KNEE

    /**
     * Sample-local soft knee: linear below KNEE, C1-continuous exponential compression above it,
     * asymptotic to CEILING. Unlike per-chunk peak normalization, a rare transient cannot lower
     * the volume of every ordinary syllable in the same 1024 ms callback chunk.
     */
    private fun limitSample(value: Float): Float {
        val magnitude = abs(value)
        if (magnitude <= KNEE) return value
        val compressed = KNEE + RANGE * (1f - exp(-(magnitude - KNEE) / RANGE))
        return if (value < 0f) -compressed else compressed
    }

    /**
     * Automatic cross-voice level matching. Piper English was measured ~4-5 dB quieter than the
     * Matcha Chinese voice (-21.3 vs ~-16.5 LUFS). Boost quiet English utterances towards the
     * Chinese RMS reference, with bounded gain; never attenuates naturally loud speech/noise.
     * Matcha output is already in range and is not passed through this function.
     */
    fun matchSpeechLevel(samples: FloatArray, targetRms: Float = 0.135f, maxGain: Float = 2.0f): FloatArray {
        if (samples.isEmpty()) return samples.copyOf()
        var sum = 0.0
        var count = 0
        for (s in samples) if (s.isFinite()) { sum += s.toDouble() * s.toDouble(); count++ }
        if (count == 0) return samples.copyOf()
        val rms = sqrt(sum / count)
        if (rms < 0.005) return samples.copyOf()
        val wanted = targetRms / rms
        if (wanted <= 1.01f) return samples.copyOf()
        val gain = min(maxGain.toDouble(), wanted).toFloat()
        return FloatArray(samples.size) { i -> if (samples[i].isFinite()) samples[i] * gain else samples[i] }
    }

    fun prepare(samples: FloatArray, sampleRate: Int): ShortArray {
        require(sampleRate > 0) { "无效采样率" }
        if (samples.isEmpty()) return ShortArray(0)
        val fadeFrames = min(samples.size / 2, sampleRate * 6 / 1000)
        return ShortArray(samples.size) { index ->
            val edgeGain = when {
                fadeFrames == 0 -> 1f
                index < fadeFrames -> index.toFloat() / fadeFrames
                index >= samples.size - fadeFrames -> (samples.size - 1 - index).toFloat() / fadeFrames
                else -> 1f
            }
            val value = if (samples[index].isFinite()) limitSample(samples[index]) * edgeGain else 0f
            (value.coerceIn(-CEILING, CEILING) * 32767f).roundToInt().toShort()
        }
    }
}
