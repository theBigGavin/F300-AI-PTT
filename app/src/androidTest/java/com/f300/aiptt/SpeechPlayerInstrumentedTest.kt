package com.f300.aiptt

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.OfflineTts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class SpeechPlayerInstrumentedTest {
    @Test
    fun mixedLanguagesSharePlaybackAndStopCancelsCleanly() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = VoiceEngine(target)
        try {
            val tts = engine.ensureTts()
            val mixed = runPlayback(tts, "你好。Hello F300.下一句。")
            assertEquals("finished:true", mixed.first)
            assertTrue(mixed.second.any { it.sampleRate == 8_000 })
            assertTrue(mixed.second.any { it.sampleRate == 16_000 })
            assertEquals("Mixed playback underruns: ${mixed.second}", 0,
                mixed.second.count { it.starvedBeforeWrite })

            val started = CountDownLatch(1)
            val stopped = runPlayback(
                tts,
                "这是一段用于验证打断行为的中文回复。第二句应该在播放过程中被用户取消。第三句不会继续播放。",
                onStarted = { started.countDown() },
                stopAfterStart = true,
                started = started,
            )
            assertEquals("finished:false", stopped.first)
        } finally {
            engine.release()
        }
    }

    private fun runPlayback(
        tts: OfflineTts,
        text: String,
        onStarted: () -> Unit = {},
        stopAfterStart: Boolean = false,
        started: CountDownLatch = CountDownLatch(1),
    ): Pair<String, List<StreamChunkTiming>> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val finished = CountDownLatch(1)
        val outcome = AtomicReference<String>()
        val chunks = Collections.synchronizedList(mutableListOf<StreamChunkTiming>())
        val player = SpeechPlayer {
            onStarted()
            started.countDown()
        }
        player.onStreamChunk = { chunks.add(it) }
        try {
            player.speakMixed(context, tts, text,
                { completed -> outcome.set("finished:$completed"); finished.countDown() },
                { error -> outcome.set("error:$error"); finished.countDown() })
            assertTrue("Initial audio timed out", started.await(45, TimeUnit.SECONDS))
            if (stopAfterStart) player.stop()
            assertTrue("Playback callback timed out: ${outcome.get()}", finished.await(15, TimeUnit.SECONDS))
            return outcome.get() to chunks.toList()
        } finally {
            player.release()
        }
    }
}
