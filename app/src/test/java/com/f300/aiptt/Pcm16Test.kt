package com.f300.aiptt

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class Pcm16Test {
    @Test
    fun decodesLittleEndianIncludingNegativeSamples() {
        val bytes = byteArrayOf(0, 0, 0, 0x80.toByte(), 0xff.toByte(), 0x7f)
        assertArrayEquals(shortArrayOf(0, -32768, 32767), Pcm16.fromLittleEndian(bytes))
    }

    @Test
    fun convertsToNormalizedFloats() {
        val result = Pcm16.toFloats(shortArrayOf(-32768, 0, 32767))
        assertEquals(-1f, result[0], 0f)
        assertEquals(0f, result[1], 0f)
        assertEquals(32767f / 32768f, result[2], 0f)
    }
}
