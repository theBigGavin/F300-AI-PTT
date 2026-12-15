package com.f300.aiptt

/** Lightweight PCM16 resampling for the device's 8 kHz Chinese and 16 kHz English engines. */
internal object PcmResampler {
    const val OUTPUT_SAMPLE_RATE = 16_000

    fun to16k(samples: ShortArray, sampleRate: Int): ShortArray {
        if (samples.isEmpty()) return ShortArray(0)
        return when (sampleRate) {
            OUTPUT_SAMPLE_RATE -> samples
            8_000 -> {
                val output = ShortArray(samples.size * 2)
                for (index in samples.indices) {
                    output[index * 2] = samples[index]
                    val next = if (index + 1 < samples.size) samples[index + 1].toInt() else samples[index].toInt()
                    output[index * 2 + 1] = ((samples[index].toInt() + next) / 2).toShort()
                }
                output
            }
            else -> throw IllegalArgumentException("不支持的播报采样率：$sampleRate")
        }
    }
}
