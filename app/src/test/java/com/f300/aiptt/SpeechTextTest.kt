package com.f300.aiptt

import com.f300.aiptt.SpeechText.Language.CHINESE
import com.f300.aiptt.SpeechText.Language.ENGLISH
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextTest {
    @Test
    fun separatesEnglishAndChineseWithoutDroppingContent() {
        val segments = SpeechText.split("你好，Hello F300，这是离线测试。")
        assertEquals(
            listOf(
                SpeechText.Segment("你好，", CHINESE),
                SpeechText.Segment("Hello F300，", ENGLISH),
                SpeechText.Segment("这是离线测试。", CHINESE),
            ),
            segments
        )
    }

    @Test
    fun keepsEnglishWordsAcronymsDigitsAndSpacesTogether() {
        assertEquals(
            listOf(SpeechText.Segment("Hello F300, this is an AI test.", ENGLISH)),
            SpeechText.split("Hello F300, this is an AI test.")
        )
    }

    @Test
    fun pureChineseAndPureEnglishUseOneEngine() {
        assertEquals(listOf(SpeechText.Segment("明天上午九点开会。", CHINESE)), SpeechText.split("明天上午九点开会。"))
        assertEquals(listOf(SpeechText.Segment("Hello world", ENGLISH)), SpeechText.split("Hello world"))
    }

    @Test
    fun chineseNumbersStayWithChineseNumberRules() {
        assertEquals(listOf(SpeechText.Segment("明天 9 点开会", CHINESE)), SpeechText.split("明天 9 点开会"))
    }

    @Test
    fun emptyAndBlankInputProduceNoPlayback() {
        assertTrue(SpeechText.split("").isEmpty())
        assertTrue(SpeechText.split("  \n").isEmpty())
    }
}
