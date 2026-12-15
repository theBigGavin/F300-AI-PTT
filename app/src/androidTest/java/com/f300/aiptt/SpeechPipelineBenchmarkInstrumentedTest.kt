package com.f300.aiptt

import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.OfflineTts
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class SpeechPipelineBenchmarkInstrumentedTest {
    @Test
    fun sentencePipelineStartsAudioBeforeWholeReplySynthesis() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = VoiceEngine(target)
        try {
            val tts = engine.ensureTts()
            tts.generate("预热", sid = 10, speed = 1.0f)
            val whole = measure(tts, pipelined = false)
            val pipeline = measure(tts, pipelined = true)
            val report = JSONObject()
                .put("device", Build.MODEL)
                .put("text", TEXT)
                .put("whole", whole)
                .put("pipeline", pipeline)
            val output = File(target.getExternalFilesDir(null), "benchmark/speech-pipeline.json").apply {
                parentFile?.mkdirs()
                writeText(report.toString(2), Charsets.UTF_8)
            }
            android.util.Log.i("F300SpeechPipeline", report.toString())
            android.util.Log.i("F300SpeechPipeline", "REPORT=${output.absolutePath}")
        } finally {
            engine.release()
        }
    }

    private fun measure(tts: OfflineTts, pipelined: Boolean): JSONObject {
        val startedAt = SystemClock.elapsedRealtime()
        val firstAudioMs = AtomicLong(-1)
        val finished = CountDownLatch(1)
        val outcome = AtomicReference<String>()
        val player = SpeechPlayer {
            firstAudioMs.compareAndSet(-1, SystemClock.elapsedRealtime() - startedAt)
        }
        val timings = Collections.synchronizedList(mutableListOf<StreamChunkTiming>())
        player.onStreamChunk = { timings.add(it) }
        try {
            val onFinished: (Boolean) -> Unit = { completed ->
                outcome.set("finished:$completed")
                finished.countDown()
            }
            val onError: (String) -> Unit = { message ->
                outcome.set("error:$message")
                finished.countDown()
            }
            if (pipelined) {
                player.speakMixed(
                    InstrumentationRegistry.getInstrumentation().targetContext,
                    tts,
                    TEXT,
                    onFinished,
                    onError
                )
            } else {
                player.speak(tts, TEXT, onFinished, onError)
            }
            assertTrue("Playback timed out", finished.await(90, TimeUnit.SECONDS))
            assertTrue("Unexpected playback outcome: ${outcome.get()}", outcome.get() == "finished:true")
            assertTrue("AudioTrack never started", firstAudioMs.get() >= 0)
            val chunks = JSONArray()
            timings.forEach { timing ->
                chunks.put(JSONObject()
                    .put("index", timing.index)
                    .put("text", timing.text)
                    .put("sampleRate", timing.sampleRate)
                    .put("audioDurationMs", timing.samples * 1000L / timing.sampleRate)
                    .put("synthesisMs", timing.synthesizedAtMs - timing.synthesisStartedAtMs)
                    .put("synthesisStartedMs", timing.synthesisStartedAtMs - startedAt)
                    .put("synthesizedMs", timing.synthesizedAtMs - startedAt)
                    .put("writeStartedMs", timing.writeStartedAtMs - startedAt)
                    .put("writesFinishedMs", timing.writesFinishedAtMs - startedAt)
                    .put("bufferedMsBeforeWrite", timing.bufferedFramesBeforeWrite * 1000L /
                        PcmResampler.OUTPUT_SAMPLE_RATE)
                    .put("starvedBeforeWrite", timing.starvedBeforeWrite))
            }
            return JSONObject()
                .put("firstAudioMs", firstAudioMs.get())
                .put("totalMs", SystemClock.elapsedRealtime() - startedAt)
                .put("chunks", chunks)
                .put("underrunCount", timings.count { it.starvedBeforeWrite })
        } finally {
            player.release()
        }
    }

    companion object {
        private const val TEXT = "你好，这是声谈离线语音基准测试。今天天气怎么样？"
    }
}
