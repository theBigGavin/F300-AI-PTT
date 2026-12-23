package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Round 106: long phone/ID-like digit runs are read digit by digit; short numbers keep cardinals. */
class PiperNumberReadingTest {
    private val lexicon: Map<String, String> = buildMap {
        put("zero", "0"); put("one", "1"); put("two", "2"); put("three", "3"); put("four", "4")
        put("five", "5"); put("six", "6"); put("seven", "7"); put("eight", "8"); put("nine", "9")
        put("forty", "F"); put("thirteen", "T"); put("hundred", "H")
        put("hello", "H"); put("call", "C"); put("f", "f")
    }
    private val tokenizer = PiperEnglishTokenizer(setOf(" "), lexicon)

    @Test
    fun phoneNumberIsReadDigitByDigit() {
        assertEquals("C 1 3 8, 0 0 1 3, 8 0 0 0", tokenizer.tokenize("call 13800138000").joinToString(""))
    }

    @Test
    fun shortNumbersKeepCardinalWords() {
        assertEquals("F 5", tokenizer.tokenize("45").joinToString(""))
        assertEquals("T", tokenizer.tokenize("13").joinToString(""))
    }

    @Test
    fun leadingZeroCodeIsReadDigitByDigit() {
        assertEquals("0 0 7", tokenizer.tokenize("007").joinToString(""))
    }

    @Test
    fun ordinaryWordsAndAlphanumericLabelsStillUseLexicon() {
        assertEquals("H", tokenizer.tokenize("hello").joinToString(""))
        assertEquals("f3 H", tokenizer.tokenize("F300").joinToString(""))
    }

    @Test
    fun phoneDigitsHaveSeparatorsSoPiperDoesNotMergeThem() {
        val tokens = tokenizer.tokenize("13800138000")
        val digitsOnly = tokens.filter { it != " " && it != "," }
        assertEquals(listOf("1", "3", "8", "0", "0", "1", "3", "8", "0", "0", "0"), digitsOnly)
        assertEquals(2, tokens.count { it == "," })
        assertTrue(tokens.count { it == " " } >= 10)
    }

    @Test
    fun phoneNumberExpandsToSpokenGroupsWithSentenceBreaks() {
        assertEquals(
            "call. one three eight. zero zero one three. eight zero zero zero.",
            LanguageSegments.expandPhoneNumbers("call 13800138000"),
        )
    }

    @Test
    fun shortNumbersAndAlphanumericLabelsAreUntouched() {
        assertEquals(
            "We need 3 or 4 agents online, or call 45 percent; F300.",
            LanguageSegments.expandPhoneNumbers("We need 3 or 4 agents online, or call 45 percent; F300."),
        )
    }

    @Test
    fun leadingZeroCodeExpandsAndPlainWordsAreUntouched() {
        assertEquals("code. zero zero seven. ok", LanguageSegments.expandPhoneNumbers("code 007 ok"))
        assertEquals("hello world", LanguageSegments.expandPhoneNumbers("hello world"))
    }

    @Test
    fun phoneAtSentenceStartOrAfterPunctuationDoesNotGainExtraBreak() {
        assertEquals("one three eight. zero zero one three. eight zero zero zero.", LanguageSegments.expandPhoneNumbers("13800138000"))
        assertEquals("call: one three eight. zero zero one three. eight zero zero zero.", LanguageSegments.expandPhoneNumbers("call: 13800138000"))
    }

    @Test
    fun phoneInsideChineseTextBecomesSpokenEnglishGroups() {
        assertEquals(
            "请拨打 one three eight. zero zero one three. eight zero zero zero. 联系",
            LanguageSegments.expandPhoneNumbers("请拨打 13800138000 联系"),
        )
    }

    @Test
    fun formattedPhoneNumbersAreRecognizedAsWholeNumbers() {
        val expectedMobile = "call. one three eight. zero zero one three. eight zero zero zero."
        assertEquals(expectedMobile, LanguageSegments.expandPhoneNumbers("call 138-0013-8000"))
        assertEquals(expectedMobile, LanguageSegments.expandPhoneNumbers("call 138 0013 8000"))
        assertEquals(
            "US. four zero zero. eight three zero. nine four one eight.",
            LanguageSegments.expandPhoneNumbers("US 400-830-9418"),
        )
        assertEquals(
            "landline. zero seven five five. one two three four. five six seven eight.",
            LanguageSegments.expandPhoneNumbers("landline 0755-12345678"),
        )
        assertEquals(
            "hotline. zero one zero. one two three four. five six seven eight.",
            LanguageSegments.expandPhoneNumbers("hotline 010-12345678"),
        )
        assertEquals(
            "local. five five five. one two three four.",
            LanguageSegments.expandPhoneNumbers("local 555-1234"),
        )
    }

    @Test
    fun datesRangesAndShortHyphenatedNumbersAreNotPhoneNumbers() {
        assertEquals("2026-12-23", LanguageSegments.expandPhoneNumbers("2026-12-23"))
        assertEquals("2026 12 23", LanguageSegments.expandPhoneNumbers("2026 12 23"))
        assertEquals("We need 3-4 agents, or 45 percent.", LanguageSegments.expandPhoneNumbers("We need 3-4 agents, or 45 percent."))
        assertEquals("version 1-2", LanguageSegments.expandPhoneNumbers("version 1-2"))
    }
}
