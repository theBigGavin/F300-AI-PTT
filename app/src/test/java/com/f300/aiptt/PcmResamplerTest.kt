package com.f300.aiptt

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmResamplerTest {
    @Test
    fun doublesEightKilohertzWithBoundedLinearInterpolation() {
        val output = PcmResampler.to16k(shortArrayOf(-1000, 1000, 3000), 8_000)
        assertArrayEquals(shortArrayOf(-1000, 0, 1000, 2000, 3000, 3000), output)
        assertEquals(6, output.size)
        assertTrue(output.all { it.toInt() in -1000..3000 })
    }

    @Test
    fun keepsSixteenKilohertzAudioWithoutACopy() {
        val input = shortArrayOf(1, 2, 3)
        assertSame(input, PcmResampler.to16k(input, 16_000))
    }

    @Test
    fun handlesEmptyAndSingleSampleInput() {
        assertTrue(PcmResampler.to16k(ShortArray(0), 8_000).isEmpty())
        assertArrayEquals(shortArrayOf(123, 123), PcmResampler.to16k(shortArrayOf(123), 8_000))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnsupportedRatesInsteadOfChangingPitch() {
        PcmResampler.to16k(shortArrayOf(1), 22_050)
    }
}
