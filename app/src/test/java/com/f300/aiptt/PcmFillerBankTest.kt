package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmFillerBankTest {
    private fun clip(ms: Int, value: Float, sampleRate: Int = 1_000): FloatArray = FloatArray(ms * sampleRate / 1_000) { value }

    @Test
    fun coldOrImpossibleRequestsReturnNullInsteadOfSilence() {
        val bank = PcmFillerBank()
        assertNull(bank.compose("zh", 3_000))
        assertTrue(bank.add("zh", "嗯……", clip(1_000, 0.5f), 1_000))
        assertNull("zero budget must not synthesize filler", bank.compose("zh", 0))
        assertNull("negative budget must not synthesize filler", bank.compose("zh", -5))
        assertNull("zero clips must not synthesize filler", bank.compose("zh", 500, maxClips = 0))
        assertNull("a language without its own clips is not filled from another language", bank.compose("en", 500))
        assertNull("budget larger than the whole bank is not padded with repeated loops", bank.compose("zh", 9_999, maxClips = 1))
    }

    @Test
    fun addRejectsInvalidSamplesAndKeepsTheBankUnchanged() {
        val bank = PcmFillerBank()
        assertFalse(bank.add("zh", "empty", FloatArray(0), 16_000))
        assertFalse(bank.add("zh", "zero-rate", clip(500, 0.2f), 0))
        assertFalse(bank.add("zh", "negative-rate", clip(500, 0.2f), -16_000))
        assertFalse(bank.add("zh", "nan", floatArrayOf(0.1f, Float.NaN, 0.2f), 1_000))
        assertFalse(bank.add("zh", "infinite", floatArrayOf(0.1f, Float.POSITIVE_INFINITY), 1_000))
        assertEquals(0L, bank.totalDurationMs("zh"))
        assertNull(bank.compose("zh", 1_000))
    }

    @Test
    fun composeConcatenatesLongestClipsFirstUntilTheBudgetIsCovered() {
        val bank = PcmFillerBank()
        assertTrue(bank.add("zh", "短", clip(1_000, 1f), 1_000))
        assertTrue(bank.add("zh", "长", clip(1_500, 2f), 1_000))
        assertEquals(2_500L, bank.totalDurationMs("zh"))
        assertEquals(2, bank.clips("zh").size)

        val output = bank.compose("zh", 2_000, maxClips = 5, startIndex = 0)
        assertNotNull(output)
        assertEquals(2_500, output!!.size)
        // sorted by duration descending: 1500 ms clip first, then the 1000 ms clip.
        assertEquals(2f, output[0], 0f)
        assertEquals(2f, output[1_499], 0f)
        assertEquals(1f, output[1_500], 0f)
        assertEquals(1f, output[2_499], 0f)
    }

    @Test
    fun maxClipsAndStartIndexRotateTheSelectionDeterministically() {
        val bank = PcmFillerBank()
        bank.add("zh", "短", clip(1_000, 1f), 1_000)
        bank.add("zh", "长", clip(1_500, 2f), 1_000)

        val single = bank.compose("zh", 1_000, maxClips = 1, startIndex = 0)
        assertNotNull(single)
        assertEquals("one clip is enough to cover 1000 ms", 1_500, single!!.size)
        assertEquals(2f, single[0], 0f)

        val rotated = bank.compose("zh", 1_500, maxClips = 5, startIndex = 1)
        assertNotNull(rotated)
        assertEquals(2_500, rotated!!.size)
        // startIndex=1 selects the 1000 ms clip first, then the 1500 ms clip.
        assertEquals(1f, rotated[0], 0f)
        assertEquals(1f, rotated[999], 0f)
        assertEquals(2f, rotated[1_000], 0f)
        assertEquals(2f, rotated[2_499], 0f)

        val wrapped = bank.compose("zh", 1_500, maxClips = 5, startIndex = 3)
        assertNotNull("startIndex wraps modulo the clip count", wrapped)
        assertEquals(rotated!!.toList(), wrapped!!.toList())
    }

    @Test
    fun languagesAreIndependentAndClearReleasesAllClips() {
        val bank = PcmFillerBank()
        bank.add("zh", "嗯", clip(500, 0.1f), 1_000)
        bank.add("en", "Hmm", clip(800, 0.2f), 1_000)
        assertEquals(500L, bank.totalDurationMs("zh"))
        assertEquals(800L, bank.totalDurationMs("en"))
        val en = bank.compose("en", 800)
        assertNotNull(en)
        assertEquals(800, en!!.size)
        assertEquals(0.2f, en[0], 0f)
        bank.clear()
        assertEquals(0L, bank.totalDurationMs("zh"))
        assertEquals(0L, bank.totalDurationMs("en"))
        assertNull(bank.compose("zh", 500))
        assertNull(bank.compose("en", 500))
    }
}
