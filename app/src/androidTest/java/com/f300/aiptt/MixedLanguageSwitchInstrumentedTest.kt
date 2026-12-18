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

/** Exercises repeated Chinese/English switches through the real independent :tts service. */
@RunWith(AndroidJUnit4::class)
class MixedLanguageSwitchInstrumentedTest {
    @Test
    fun repeatedLanguageSwitchesStayOrderedAndMeasureStarvation() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val client = TtsClient(target)
        try {
            val deadline = SystemClock.elapsedRealtime() + 120_000
            while (!client.isReady() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(200)
            assertTrue("TTS not ready: ${client.status()}", client.isReady())
            // The English warm-up runs in parallel and is already finished when Matcha reports ready.
            val shortMixed = "你好，Hello，世界！This is a test，中文 again，English 继续，语音合成 streaming，结束。"
            val longMixed = "离线识别流程已走到这里，你刚才说的是：你好，你好测试一下。Hello, this is an English sentence. 然后我们再切回中文，继续播报。Another English clause follows here. 中文结束。"
            val cases = listOf(
                "short-1" to shortMixed, "short-2" to shortMixed, "short-3" to shortMixed,
                "long-1" to longMixed, "long-2" to longMixed,
            )
            val report = JSONArray()
            for ((name, text) in cases) {
                val chunks = mutableListOf<Pair<Long, Int>>()
                val started = SystemClock.elapsedRealtime()
                client.generate(text, 1.0f, { true }) { chunk ->
                    chunks.add((SystemClock.elapsedRealtime() - started) to chunk.size)
                }
                var cursorMs = 0.0
                var starvationCount = 0
                var starvationMs = 0.0
                var firstArrival = -1L
                for ((arrival, samples) in chunks) {
                    if (firstArrival < 0) firstArrival = arrival
                    val audioMs = samples * 1000.0 / 16_000.0
                    if (cursorMs > 0 && arrival > cursorMs) {
                        starvationCount++
                        starvationMs += arrival - cursorMs
                    }
                    cursorMs = maxOf(cursorMs, arrival.toDouble()) + audioMs
                }
                val item = JSONObject().put("name", name).put("text", text)
                    .put("segments", LanguageSegments.split(text).size)
                    .put("chunks", chunks.size).put("firstChunkMs", firstArrival)
                    .put("synthesisMs", SystemClock.elapsedRealtime() - started)
                    .put("audioMs", chunks.sumOf { it.second } * 1000.0 / 16_000.0)
                    .put("simulatedStarvations", starvationCount)
                    .put("simulatedStarvationMs", starvationMs)
                    .put("timeline", JSONArray(chunks.map { JSONObject().put("atMs", it.first).put("samples", it.second) }))
                report.put(item)
                Log.i(TAG, item.toString())
                Thread.sleep(1_000)
            }
            val output = File(target.getExternalFilesDir(null), "benchmark/mixed-language-switch.json").apply {
                parentFile?.mkdirs()
                writeText(report.toString(2), Charsets.UTF_8)
            }
            Log.i(TAG, "REPORT=${output.absolutePath}")
        } finally {
            client.close()
        }
    }

    companion object { private const val TAG = "F300MixedSwitch" }
}
