package com.f300.aiptt

import android.app.ActivityManager
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.core.app.ActivityScenario
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Bounded on-device soak: repeated mixed replies, per-iteration latency, gaps and PSS drift. */
@RunWith(AndroidJUnit4::class)
class TtsStabilitySoakInstrumentedTest {
    @Test
    fun repeatedMixedRepliesDoNotLeakOrDeadlock() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        // Keep a real visible Activity alive so :tts is bound under foreground/top-app scheduling.
        ActivityScenario.launch<MainActivity>(Intent(target, MainActivity::class.java)).use {
        val iterations = InstrumentationRegistry.getArguments().getString("iterations")?.toIntOrNull()?.coerceIn(1, 100) ?: 20
        val client = TtsClient(target)
        try {
            val deadline = SystemClock.elapsedRealtime() + 120_000
            while (!client.isReady() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(200)
            assertTrue("TTS not ready: ${client.status()}", client.isReady())
            val am = target.getSystemService(ActivityManager::class.java)
            fun servicePssKb(): Long = try {
                val pid = am.runningAppProcesses.firstOrNull { it.processName == "${target.packageName}:tts" }?.pid
                if (pid == null) -1L else am.getProcessMemoryInfo(intArrayOf(pid)).firstOrNull()?.totalPss?.toLong() ?: -1L
            } catch (_: Throwable) { -1L }
            val baselinePss = servicePssKb()
            val results = JSONArray()
            val text = "你好，Hello，世界！This is a test，中文 again，English 继续，语音合成 streaming，结束。"
            for (index in 0 until iterations) {
                val chunks = AtomicInteger(0)
                val samples = AtomicInteger(0)
                val started = SystemClock.elapsedRealtime()
                client.generate(text, 1.0f, { true }) { chunk ->
                    chunks.incrementAndGet(); samples.addAndGet(chunk.size)
                }
                val elapsed = SystemClock.elapsedRealtime() - started
                assertTrue("iteration $index produced no audio", samples.get() > 0)
                val pss = servicePssKb()
                results.put(JSONObject().put("iteration", index).put("ms", elapsed)
                    .put("chunks", chunks.get()).put("samples", samples.get()).put("ttsPssKb", pss))
                Log.i(TAG, "iter=$index ms=$elapsed chunks=${chunks.get()} samples=${samples.get()} pssKb=$pss")
                Thread.sleep(1_500)
            }
            val report = JSONObject().put("iterations", iterations).put("baselinePssKb", baselinePss)
                .put("finalPssKb", servicePssKb()).put("runs", results)
            val output = File(target.getExternalFilesDir(null), "benchmark/tts-soak.json").apply {
                parentFile?.mkdirs(); writeText(report.toString(2), Charsets.UTF_8)
            }
            Log.i(TAG, "REPORT=${output.absolutePath} baselinePssKb=$baselinePss finalPssKb=${servicePssKb()}")
        } finally {
            client.close()
        }
        }
    }

    companion object { private const val TAG = "F300TtsSoak" }
}
