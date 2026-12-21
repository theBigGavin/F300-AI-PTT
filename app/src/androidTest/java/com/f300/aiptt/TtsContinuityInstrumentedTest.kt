package com.f300.aiptt

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Measures sentence-to-sentence continuity on the real :tts Binder service.
 * Playback is simulated against AudioTrack consumption at 16 kHz: each returned chunk extends the
 * buffered end timestamp; arriving after that timestamp is an audible starvation gap.
 */
@RunWith(AndroidJUnit4::class)
class TtsContinuityInstrumentedTest {
    @Test
    fun realAudioTrackPlaybackUsesPrebufferToAvoidUnderruns() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        InstrumentationRegistry.getArguments().getString("bufferMs")?.toLongOrNull()?.coerceIn(250L, 20_000L)?.let { SpeechPlayer.INITIAL_BUFFER_MS = it }
        val client = TtsClient(target)
        try {
            val deadline = SystemClock.elapsedRealtime() + 120_000
            while (!client.isReady() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(200)
            assertTrue("TTS service not ready: ${client.status()}", client.isReady())
            Thread.sleep(2_000)
            val cases = linkedMapOf(
                    "zh_multi" to "你好，欢迎使用声谈。今天天气不错。我们继续测试长句子的播报速度和连续性。请核对每句话是否完整。",
                    "en_multi" to "Hello, welcome to ShengTan. The weather is nice today. We are testing continuous speech playback. Please check that every sentence is complete.",
                    "switch_sentences" to "你好，欢迎使用声谈。Hello, this is an English sentence. 现在继续中文播报。Another English sentence follows. 最后回到中文。",
                    "switch_fragments" to "你好，Hello，世界！This is a test，中文 again，English 继续，语音合成 streaming，结束。",
            )
            val tag = InstrumentationRegistry.getArguments().getString("tag")?.takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,48}")) } ?: "run"
            val results = JSONArray()
            for ((name, text) in cases) {
                val started = SystemClock.elapsedRealtime()
                val playbackStartedMs = AtomicLong(-1L)
                val player = SpeechPlayer { playbackStartedMs.compareAndSet(-1L, SystemClock.elapsedRealtime() - started) }
                try {
                    val finished = CountDownLatch(1)
                    val outcome = AtomicReference("timeout")
                    val timings = ArrayList<StreamChunkTiming>()
                    player.onStreamChunk = { synchronized(timings) { timings.add(it) } }
                    player.speak(client, text, { completed -> outcome.set("finished:$completed"); finished.countDown() }, { message -> outcome.set("error:$message"); finished.countDown() })
                    assertTrue("Playback timed out for $name", finished.await(70, TimeUnit.SECONDS))
                    val totalMs = SystemClock.elapsedRealtime() - started
                    val chunks = JSONArray()
                    synchronized(timings) {
                        timings.forEach { t ->
                            chunks.put(JSONObject().put("index", t.index)
                                .put("synthesizedMs", t.synthesizedAtMs - started)
                                .put("writeStartedMs", t.writeStartedAtMs - started)
                                .put("writesFinishedMs", t.writesFinishedAtMs - started)
                                .put("audioMs", t.samples * 1000L / t.sampleRate)
                                .put("bufferedMsBeforeWrite", t.bufferedFramesBeforeWrite * 1000L / PcmResampler.OUTPUT_SAMPLE_RATE)
                                .put("starvedBeforeWrite", t.starvedBeforeWrite))
                        }
                    }
                    val report = JSONObject().put("name", name).put("text", text).put("outcome", outcome.get())
                        .put("playbackStartedMs", playbackStartedMs.get()).put("totalMs", totalMs)
                        .put("initialBufferMs", SpeechPlayer.targetBufferMs(text))
                        .put("underrunCount", synchronized(timings) { timings.count { it.starvedBeforeWrite } })
                        .put("chunks", chunks)
                    results.put(report)
                    Log.i(TAG, "PLAYBACK $report")
                    Thread.sleep(500)
                } finally {
                    player.release()
                }
            }
            val output = File(target.getExternalFilesDir(null), "benchmark/tts-playback-$tag.json")
            output.writeText(JSONObject().put("tag", tag).put("forcedBufferMs", SpeechPlayer.INITIAL_BUFFER_MS).put("results", results).toString(2), Charsets.UTF_8)
        } finally { client.close() }
    }

    @Test
    fun measureChineseEnglishAndSwitchingContinuity() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val client = TtsClient(target)
        try {
            val deadline = SystemClock.elapsedRealtime() + 120_000
            while (!client.isReady() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(200)
            assertTrue("TTS service not ready: ${client.status()}", client.isReady())
            Thread.sleep(2_000)
            val rate = client.sampleRate().coerceAtLeast(8_000)
            // Warm both language paths and the JIT/native caches before measuring.
            val warm = JSONArray()
            warm.put(safeMeasure(client, rate, "warm-zh", "你好。"))
            warm.put(safeMeasure(client, rate, "warm-en", "Hello."))
            val cases = linkedMapOf(
                "zh_multi" to "你好，欢迎使用声谈。今天天气不错。我们继续测试长句子的播报速度和连续性。请核对每句话是否完整。",
                "en_multi" to "Hello, welcome to ShengTan. The weather is nice today. We are testing continuous speech playback. Please check that every sentence is complete.",
                "switch_sentences" to "你好，欢迎使用声谈。Hello, this is an English sentence. 现在继续中文播报。Another English sentence follows. 最后回到中文。",
                "switch_fragments" to "你好，Hello，世界！This is a test，中文 again，English 继续，语音合成 streaming，结束。",
            )
            val repeats = InstrumentationRegistry.getArguments().getString("repeats")?.toIntOrNull()?.coerceIn(1, 5) ?: 1
            val tag = InstrumentationRegistry.getArguments().getString("tag")?.takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,48}")) } ?: "run"
            val report = JSONObject().put("schema", "shengtan.tts-continuity/1").put("tag", tag).put("sampleRate", rate)
                .put("callbackLimitSamples", 16_384).put("repeats", repeats)
            report.put("warmup", warm)
            val results = JSONArray()
            for (round in 0 until repeats) for ((name, text) in cases) {
                Thread.sleep(1_200)
                val result = safeMeasure(client, rate, name, text).put("round", round)
                results.put(result)
                Log.i(TAG, result.toString())
            }
            report.put("results", results)
            val output = File(target.getExternalFilesDir(null), "benchmark/tts-continuity-$tag.json").apply {
                parentFile?.mkdirs(); writeText(report.toString(2), Charsets.UTF_8)
            }
            Log.i(TAG, "REPORT=${output.absolutePath}")
        } finally {
            client.close()
        }
    }

    private fun safeMeasure(client: TtsClient, rate: Int, name: String, text: String): JSONObject = try {
        measure(client, rate, name, text)
    } catch (error: Throwable) {
        JSONObject().put("name", name).put("text", text).put("error", "${error.javaClass.simpleName}: ${error.message}")
    }

    private fun measure(client: TtsClient, rate: Int, name: String, text: String): JSONObject {
        val chunks = AtomicInteger(0)
        val samplesTotal = AtomicInteger(0)
        val arrivals = ArrayList<Pair<Long, Int>>()
        val started = SystemClock.elapsedRealtime()
        client.generate(text, 1.0f, { true }, timeoutMs = 30_000) { chunk ->
            chunks.incrementAndGet()
            samplesTotal.addAndGet(chunk.size)
            synchronized(arrivals) { arrivals.add((SystemClock.elapsedRealtime() - started) to chunk.size) }
        }
        val synthesisMs = SystemClock.elapsedRealtime() - started
        var firstAt = -1L
        var audioUntil = -1L
        var audioMs = 0.0
        var starvations = 0
        var starvationMs = 0.0
        var maxGapMs = 0.0
        val timeline = JSONArray()
        for ((at, size) in synchronized(arrivals) { arrivals.toList() }) {
            val durationMs = size * 1000.0 / rate
            timeline.put(JSONObject().put("atMs", at).put("samples", size).put("audioMs", durationMs))
            if (firstAt < 0) {
                firstAt = at
                audioUntil = at
            } else if (at > audioUntil) {
                val gap = (at - audioUntil).toDouble()
                starvations++
                starvationMs += gap
                if (gap > maxGapMs) maxGapMs = gap
            }
            audioUntil = maxOf(audioUntil, at.toLong()) + (size * 1000L / rate)
            audioMs += durationMs
        }
        return JSONObject().put("name", name).put("text", text)
            .put("firstChunkMs", firstAt).put("synthesisMs", synthesisMs)
            .put("chunks", chunks.get()).put("samples", samplesTotal.get()).put("audioMs", audioMs)
            .put("simulatedStarvations", starvations).put("simulatedStarvationMs", starvationMs)
            .put("maxStarvationGapMs", maxGapMs)
            .put("synthesisRtf", synthesisMs / audioMs)
            .put("timeline", timeline)
    }

    companion object { private const val TAG = "F300TtsContinuity" }
}
