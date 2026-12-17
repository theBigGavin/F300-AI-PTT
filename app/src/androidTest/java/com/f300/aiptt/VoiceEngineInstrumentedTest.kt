package com.f300.aiptt

import android.os.SystemClock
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
            val initStartedAt = SystemClock.elapsedRealtime()
            engine.initialize()
            val activityManager = target.getSystemService(android.app.ActivityManager::class.java)
            val memory = activityManager.getProcessMemoryInfo(intArrayOf(android.os.Process.myPid())).first()
            Log.i(
                "F300VoiceTest",
                "INIT_TOTAL_MS=${SystemClock.elapsedRealtime() - initStartedAt} PSS_AFTER_INIT_KB=${memory.totalPss}",
            )

            // Feed the same real recording in 100 ms chunks, decode a midpoint preview,
            // then verify that the tail-inclusive streaming result matches one-shot ASR.
            val streaming = engine.newStreamingSession()
            val midpoint = pcm.size / 2
            var offset = 0
            while (offset < midpoint) {
                val end = minOf(offset + 1600, midpoint)
                streaming.append(pcm.copyOfRange(offset, end))
                offset = end
            }
            val partial = streaming.decode()
            Log.i("F300VoiceTest", "ASR_PARTIAL=$partial")
            assertTrue("Streaming preview returned blank text", partial.isNotBlank())
            assertTrue("Streaming preview did not recognize Chinese", partial.any { it in '\u4e00'..'\u9fff' })
            streaming.append(pcm.copyOfRange(midpoint, pcm.size))
            val streamedText = streaming.decode(final = true)
            Log.i("F300VoiceTest", "ASR_STREAM_FINAL=$streamedText")

            val text = engine.recognize(pcm)
            Log.i("F300VoiceTest", "ASR_RESULT=$text")
            assertTrue("ASR returned blank text", text.isNotBlank())
            assertTrue("ASR did not recognize Chinese", text.any { it in '\u4e00'..'\u9fff' })
            assertTrue("Final ASR did not restore punctuation: $text", text.any { it in "，。！？；：" })
            assertEquals("Streaming final result must include every queued chunk", text, streamedText)

            val tts = engine.tts ?: throw AssertionError("TTS was not initialized")
            assertEquals(1, tts.numSpeakers())
            assertEquals(16000, tts.sampleRate())
            val synthesisStartedAt = SystemClock.elapsedRealtime()
            val audio = tts.generate("你好，这是离线语音测试。", sid = 0, speed = 1.0f)
            Log.i("F300VoiceTest", "TTS_CHINESE_MS=${SystemClock.elapsedRealtime() - synthesisStartedAt}")
            assertEquals(tts.sampleRate(), audio.sampleRate)
            assertTrue(audio.samples.size > tts.sampleRate() / 2)
            assertTrue(audio.samples.any { max(it, -it) > 0.01f })
            val chinesePeak = audio.samples.maxOf { max(it, -it) }
            val chineseRms = kotlin.math.sqrt(audio.samples.map { it * it }.average())
            Log.i("F300AudioTest", "Chinese sampleRate=${audio.sampleRate} samples=${audio.samples.size} peak=$chinesePeak rms=$chineseRms")

            assertPlayback(tts, "离线播报测试。")
            assertPlayback(tts, "AI")
            assertPlayback(tts, "Hello F300, this is an offline English test.")
            assertPlayback(tts, "你好，Hello F300，现在支持中英文混读。")
            assertPlaybackCanBeStopped(tts)
        } finally {
            engine.release()
        }
    }

    private fun assertPlaybackCanBeStopped(tts: com.k2fsa.sherpa.onnx.OfflineTts) {
        val playback = SpeechPlayer()
        val finished = CountDownLatch(1)
        val outcome = AtomicReference<String>()
        try {
            playback.speak(
                tts,
                "This is a long offline English playback used to verify cancellation without stale audio. " +
                    "The listener should stop as soon as the user presses the push to talk button.",
                { completed ->
                    outcome.set("finished:$completed")
                    finished.countDown()
                },
                { message ->
                    outcome.set("error:$message")
                    finished.countDown()
                }
            )
            Thread.sleep(300)
            playback.stop()
            assertTrue("Cancelled playback did not finish", finished.await(15, TimeUnit.SECONDS))
            assertEquals("finished:false", outcome.get())
        } finally {
            playback.release()
        }
    }

    private fun assertPlayback(tts: com.k2fsa.sherpa.onnx.OfflineTts, text: String) {
        val playback = SpeechPlayer()
        val finished = CountDownLatch(1)
        val outcome = AtomicReference<String>()
        try {
            playback.speak(tts, text, { completed ->
                outcome.set("finished:$completed")
                finished.countDown()
            }, { message ->
                outcome.set("error:$message")
                finished.countDown()
            })
            assertTrue("Audio playback timed out: $text", finished.await(60, TimeUnit.SECONDS))
            assertEquals("finished:true", outcome.get())
        } finally {
            playback.release()
        }
    }
}
