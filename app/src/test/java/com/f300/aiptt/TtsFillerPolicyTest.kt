package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsFillerPolicyTest {
    @Test
    fun fillerLanguageOnlyAppliesToPureLanguageWorkers() {
        assertEquals("zh", TtsFillerPolicy.pacingLanguage(perItemLanguage = false, isEnglish = false, spokenEnglish = false))
        assertEquals("en", TtsFillerPolicy.pacingLanguage(perItemLanguage = false, isEnglish = true, spokenEnglish = true))
        assertNull(TtsFillerPolicy.pacingLanguage(perItemLanguage = true, isEnglish = false, spokenEnglish = false))
        assertNull(TtsFillerPolicy.pacingLanguage(perItemLanguage = false, isEnglish = false, spokenEnglish = true))
    }

    @Test
    fun onlyLongMultiSentenceRepliesReceiveFillersAndOperatorCanDisableThem() {
        assertTrue(TtsFillerPolicy.longInteractiveReply(itemCount = 2, totalChars = 181))
        assertFalse("exactly 180 chars stays verbatim", TtsFillerPolicy.longInteractiveReply(itemCount = 2, totalChars = 180))
        assertFalse("single utterance never gets filler", TtsFillerPolicy.longInteractiveReply(itemCount = 1, totalChars = 5_000))
        assertTrue(TtsFillerPolicy.shouldInsert(enabled = true, language = "zh", itemCount = 3, totalChars = 500))
        assertFalse(TtsFillerPolicy.shouldInsert(enabled = false, language = "zh", itemCount = 3, totalChars = 500))
        assertFalse(TtsFillerPolicy.shouldInsert(enabled = true, language = null, itemCount = 3, totalChars = 500))
        assertFalse(TtsFillerPolicy.shouldInsert(enabled = true, language = "en", itemCount = 2, totalChars = 180))
    }

    @Test
    fun prefixBudgetsAreLanguageSpecificAndBounded() {
        assertEquals(3_000L, TtsFillerPolicy.initialFillerMs("zh"))
        assertEquals(4_800L, TtsFillerPolicy.initialFillerMs("en"))
        assertTrue(TtsFillerPolicy.MAX_PREFIX_CLIPS in 1..8)
        assertTrue(TtsFillerPolicy.MAX_GAP_CLIPS in 1..8)
    }
}
