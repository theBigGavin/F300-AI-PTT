package com.f300.aiptt

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.WaveReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max

/** Runs the real ARMv7 native engine on the target device, not a desktop stub. */
@RunWith(AndroidJUnit4::class)
class VoiceEngineInstrumentedTest {
    @Test
    fun realChineseAsrAndOfflineTtsProduceUsableOutput() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val testContext = InstrumentationRegistry.getInstrumentation().context
        val wave = WaveReader.readWave(testContext.assets, "test_zh.wav")
        assertEquals(16000, wave.sampleRate)
        assertTrue(wave.samples.size > 16000)

        val pcm = ShortArray(wave.samples.size) { index ->
            (wave.samples[index].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        val engine = VoiceEngine(target)
        try {
            engine.initialize()
            val text = engine.recognize(pcm)
            Log.i("F300VoiceTest", "ASR_RESULT=$text")
            assertTrue("ASR returned blank text", text.isNotBlank())
            assertTrue("ASR did not recognize Chinese", text.any { it in '\u4e00'..'\u9fff' })

            val tts = engine.tts ?: throw AssertionError("TTS was not initialized")
            assertEquals(174, tts.numSpeakers())
            val audio = tts.generate("你好，这是离线语音测试。", sid = 10, speed = 1.0f)
            assertEquals(tts.sampleRate(), audio.sampleRate)
            assertTrue(audio.samples.size > tts.sampleRate() / 2)
            assertTrue(audio.samples.any { max(it, -it) > 0.01f })

            val playback = SpeechPlayer()
            val finished = CountDownLatch(1)
            val outcome = AtomicReference<String>()
            try {
                playback.speak(tts, "离线播报测试。", { completed ->
                    outcome.set("finished:$completed")
                    finished.countDown()
                }, { message ->
                    outcome.set("error:$message")
                    finished.countDown()
                })
                assertTrue("Audio playback timed out", finished.await(60, TimeUnit.SECONDS))
                assertEquals("finished:true", outcome.get())
            } finally {
                playback.release()
            }
        } finally {
            engine.release()
        }
    }
}
