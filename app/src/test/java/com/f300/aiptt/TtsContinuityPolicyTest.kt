package com.f300.aiptt

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class TtsContinuityPolicyTest {
    @After
    fun resetOverride() {
        SpeechPlayer.INITIAL_BUFFER_MS = 0L
    }

    @Test
    fun lookaheadIsLongerWhenPiperAndMatchaShareTheDevice() {
        assertEquals(3_000L, SpeechPlayer.targetBufferMs("今天天气不错，我们继续测试语音播报。"))
        assertEquals(4_500L, SpeechPlayer.targetBufferMs("Hello, this is an offline English sentence."))
        assertEquals(5_500L, SpeechPlayer.targetBufferMs("你好，欢迎使用声谈。Hello, this is an English sentence. 现在继续中文播报。"))
        assertEquals(5_500L, SpeechPlayer.targetBufferMs("你好，Hello，世界！This is a test，中文 again。"))
    }

    @Test
    fun experimentCanForceAFixedThresholdWithoutChangingTheDefault() {
        SpeechPlayer.INITIAL_BUFFER_MS = 3_000L
        assertEquals(3_000L, SpeechPlayer.targetBufferMs("你好。Hello."))
        SpeechPlayer.INITIAL_BUFFER_MS = 0L
        assertEquals(5_500L, SpeechPlayer.targetBufferMs("你好。Hello."))
    }
}
