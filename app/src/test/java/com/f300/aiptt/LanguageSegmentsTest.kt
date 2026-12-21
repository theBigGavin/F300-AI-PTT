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

    @Test
    fun chineseWithDigitsPercentagesAndAsciiPunctuationStaysChinese() {
        val text = "故宫始建于1406年，占地约72%，票价60元(旺季), 2026-12-19更新。"
        val segments = LanguageSegments.split(text)
        assertEquals(1, segments.size)
        assertEquals(false, segments[0].english)
        assertEquals(text, segments[0].text)
    }

    @Test
    fun standaloneNumberIsNotSentToEnglishPiper() {
        assertEquals(listOf(false), LanguageSegments.split("2026年有365天。").map { it.english })
        assertEquals(listOf(false), LanguageSegments.split("22%").map { it.english })
    }

    @Test
    fun realEnglishWordsStillSplitFromChineseContainingNumbers() {
        val segments = LanguageSegments.split("你好，AI 助手2026版已上线，欢迎试用。")
        assertEquals(listOf("你好，", "AI", "助手2026版已上线，欢迎试用。"), segments.map { it.text })
        assertEquals(listOf(false, true, false), segments.map { it.english })
    }

    @Test
    fun embeddedRegionAndNetworkCodesStayInChineseSegment() {
        val text = "以色列在约旦河西岸C区推进计划，E1地区另有安排；5G网络与X光设备不在讨论范围。"
        val segments = LanguageSegments.split(text)
        assertEquals(1, segments.size)
        assertEquals(false, segments[0].english)
        assertEquals(text, segments[0].text)
        val mixed = LanguageSegments.split("C区和E1地区的API都正常。")
        assertEquals(listOf("C区和E1地区的", "API", "都正常。"), mixed.map { it.text })
        assertEquals(listOf(false, true, false), mixed.map { it.english })
    }

    @Test
    fun englishParagraphSplitsIntoSentencesForStreaming() {
        val chunks = LanguageSegments.splitEnglish("Hello there. This is a second sentence! And a third?")
        assertEquals(listOf("Hello there.", "This is a second sentence!", "And a third?"), chunks)
    }

    @Test
    fun overlongEnglishUtteranceIsBoundedAtWordBoundary() {
        val text = List(50) { "word$it" }.joinToString(" ")
        val chunks = LanguageSegments.splitEnglish(text, maxChars = 60)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 60 })
        assertEquals(text.split(" ").filter { it.isNotEmpty() }, chunks.flatMap { it.split(" ") })
    }

    @Test
    fun longChineseUsesShortFirstWindowThenBoundedBatchesWithoutLoss() {
        val sentences = List(24) { "这是第${it + 1}句用于长文本压力测试的中文句子，它包含数字${100 + it}和标点。" }
        val text = sentences.joinToString("")
        assertTrue(text.length > 500)
        val chunks = LanguageSegments.splitChinese(text)
        assertTrue(chunks.size > 3)
        assertTrue(chunks.first().length <= 12)
        assertTrue(chunks.drop(1).all { it.length <= 240 })
        assertTrue(chunks[1].length <= 24)
        assertTrue(chunks.drop(2).all { it.length <= 240 })
        assertEquals(text.filterNot { it.isWhitespace() }, chunks.joinToString("").filterNot { it.isWhitespace() })
    }

    @Test
    fun shortChineseReplyStaysSingleNativeRequest() {
        val text = "你好，欢迎使用声谈。今天天气不错。请核对每句话是否完整。"
        assertEquals(listOf(text), LanguageSegments.splitChinese(text))
    }
}
