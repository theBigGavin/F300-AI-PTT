package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageSegmentsTest {
    @Test
    fun mixedReplySplitsChineseAndEnglishWithoutDroppingWords() {
        val segments = LanguageSegments.split("本机测试回复，不是 AI 内容。")
        assertEquals(listOf("本机测试回复，不是", "AI", "内容。"), segments.map { it.text })
        assertEquals(listOf(false, true, false), segments.map { it.english })
    }

    @Test
    fun fullEnglishSentenceStaysTogether() {
        val segments = LanguageSegments.split("Hello F300, this is an offline English test.")
        assertEquals(1, segments.size)
        assertTrue(segments[0].english)
        assertEquals("Hello F300, this is an offline English test.", segments[0].text)
    }
}
