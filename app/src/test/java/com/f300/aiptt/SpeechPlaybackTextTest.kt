package com.f300.aiptt

import com.f300.aiptt.SpeechText.Language.CHINESE
import com.f300.aiptt.SpeechText.Language.ENGLISH
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechPlaybackTextTest {
    @Test
    fun keepsChineseTogetherForNativeStreamingAcrossSentenceBoundaries() {
        assertEquals(
            listOf(SpeechText.Segment("第一句。第二句！第三句", CHINESE)),
            SpeechText.splitForPlayback("第一句。第二句！第三句")
        )
    }

    @Test
    fun longEnglishUsesWordBoundariesAndDropsNoWords() {
        val input = "This is a deliberately long offline English response that should be divided into bounded chunks without cutting ordinary words or losing any content."
        val chunks = SpeechText.splitForPlayback(input, maxCharacters = 40)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.language == ENGLISH })
        assertTrue(chunks.all { it.text.length <= 54 })
        assertEquals(input.split(' '), chunks.joinToString(" ") { it.text }.split(' '))
    }

    @Test
    fun mixedLanguagePlaybackKeepsTheMatchingEngineForEveryChunk() {
        assertEquals(
            listOf(
                SpeechText.Segment("你好。", CHINESE),
                SpeechText.Segment("Hello F300.", ENGLISH),
                SpeechText.Segment("下一句。", CHINESE),
            ),
            SpeechText.splitForPlayback("你好。Hello F300.下一句。")
        )
    }

    @Test
    fun decimalNumbersAreNotSplitAtTheDecimalPoint() {
        assertEquals(
            listOf(SpeechText.Segment("The value is 3.14159 and remains intact", ENGLISH)),
            SpeechText.splitForPlayback("The value is 3.14159 and remains intact")
        )
    }
}
