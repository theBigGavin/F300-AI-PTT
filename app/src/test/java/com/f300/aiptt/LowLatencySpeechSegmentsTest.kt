package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R204: natural short first clause for faster first audio; never split numbers/ASCII tokens. */
class LowLatencySpeechSegmentsTest {
    @Test fun keepsFullShortReplyAndEmitsNothingForBlank() {
        assertEquals(listOf("好的，收到了。"), LowLatencySpeechSegments.split("好的，收到了。"))
        assertTrue(LowLatencySpeechSegments.split("  \n ").isEmpty())
    }

    @Test fun firstClauseIsShortAndAllTextIsPreservedInOrder() {
        val reply = "记下了：版本 0.4.2，完成进度 48.2%，日期 12 月 30 日。数字整理通过，稍后继续发布。"
        val pieces = LowLatencySpeechSegments.split(reply)
        assertTrue(pieces.size >= 3)
        assertTrue(pieces.first().length <= 16)
        assertEquals(reply.replace(" ", ""), pieces.joinToString("").replace(" ", ""))
        assertTrue(pieces.all { it.isNotBlank() })
        assertTrue(pieces.first().endsWith("，"))
        assertEquals(1, pieces.sumOf { Regex("0\\.4\\.2").findAll(it).count() })
        assertEquals(1, pieces.sumOf { Regex("48\\.2%").findAll(it).count() })
    }

    @Test fun longAsciiTokenIsNeverCutEvenPastLimit() {
        val url = "https://example.test/very/long/path/version-0.4.2.apk"
        val pieces = LowLatencySpeechSegments.split("版本在 ${url} 这里，请查看。")
        assertTrue(pieces.any { it.contains(url) })
        assertEquals(1, pieces.sumOf { Regex(Regex.escape(url)).findAll(it).count() })
    }
}
