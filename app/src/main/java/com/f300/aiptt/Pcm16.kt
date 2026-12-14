package com.f300.aiptt

/** Shared little-endian PCM16 conversion used by recording and recognition. */
object Pcm16 {
    fun fromLittleEndian(bytes: ByteArray): ShortArray = ShortArray(bytes.size / 2) { index ->
        val low = bytes[index * 2].toInt() and 0xff
        val high = bytes[index * 2 + 1].toInt()
        ((high shl 8) or low).toShort()
    }

    fun toFloats(samples: ShortArray): FloatArray = FloatArray(samples.size) {
        samples[it] / 32768.0f
    }
}
