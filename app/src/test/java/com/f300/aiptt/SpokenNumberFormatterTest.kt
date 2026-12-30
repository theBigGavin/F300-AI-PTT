package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Test

/** R203: display-only Arabic normalization for explicit ASR numerals, never idioms. */
class SpokenNumberFormatterTest {
    @Test fun percentagesDecimalsVersionsAndClockTimes() {
        assertEquals("今天气温12.5度，相对湿度48.2%，降水概率0%。", SpokenNumberFormatter.normalizeForDisplay("今天气温十二点五度，相对湿度百分之四十八点二，降水概率百分之零。"))
        assertEquals("版本0.4.2已经发布。", SpokenNumberFormatter.normalizeForDisplay("版本零点四点二已经发布。"))
        assertEquals("下午03:25开会，08:00:05结束。", SpokenNumberFormatter.normalizeForDisplay("下午三点二十五分开会，八点零分五秒结束。"))
    }

    @Test fun countedQuantitiesDatesYearsAndOrdinals() {
        assertEquals("这里有256个人，共1005元。", SpokenNumberFormatter.normalizeForDisplay("这里有两百五十六个人，共一千零五元。"))
        assertEquals("2026年12月30日，距离目标1.5公里，第13次检查。", SpokenNumberFormatter.normalizeForDisplay("二〇二六年十二月三十日，距离目标一点五公里，第十三次检查。"))
        assertEquals("大约20个，持续3小时，1次完成。", SpokenNumberFormatter.normalizeForDisplay("大约二十个，持续三小时，一次完成。"))
    }

    @Test fun digitCodesPreserveLeadingZeroAndExistingArabicIsUntouched() {
        assertEquals("编号013800138000，共2026年。", SpokenNumberFormatter.normalizeForDisplay("编号零幺三八零零幺三八零零零，共二〇二六年。"))
        assertEquals("已是 0.4.2，共 1,234 元，HTTPS 256。", SpokenNumberFormatter.normalizeForDisplay("已是 0.4.2，共 1,234 元，HTTPS 256。"))
    }

    @Test fun ordinaryWordsWithNumeralCharactersAreNotRewritten() {
        val idioms = listOf("我们一起统一一下，万一失败了也十分感谢，不要一直说一点点。", "他十分满意，一百度左右的开水要放一会儿。", "三五个人一起去，千万注意安全。")
        for (text in idioms) assertEquals(text, SpokenNumberFormatter.normalizeForDisplay(text))
    }

    @Test fun parserHandlesChinesePlaceValuesSafely() {
        assertEquals("12", SpokenNumberFormatter.arabic("十二"))
        assertEquals("20", SpokenNumberFormatter.arabic("二十"))
        assertEquals("105", SpokenNumberFormatter.arabic("一百零五"))
        assertEquals("100000", SpokenNumberFormatter.arabic("十万"))
        assertEquals("12345678", SpokenNumberFormatter.arabic("一千二百三十四万五千六百七十八"))
        assertEquals("13800138000", SpokenNumberFormatter.arabic("幺三八零零幺三八零零零"))
        assertEquals(null, SpokenNumberFormatter.arabic("几百"))
        assertEquals(null, SpokenNumberFormatter.arabic("十十"))
    }
}
