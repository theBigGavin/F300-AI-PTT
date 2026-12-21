package com.f300.aiptt

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Long-form evaluation stress on the real :tts Binder service.
 * Reads <external files>/benchmark/eval-corpus.json; writes an incremental report after every document.
 * Optional instrumentation args: tag, ids (comma-separated document ids), timeoutMs, warmup=0|1.
 */
@RunWith(AndroidJUnit4::class)
class TtsLongFormStressInstrumentedTest {
    @Test
    fun runLongFormEvaluationCorpusThroughRealTtsService() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        val tag = args.getString("tag")?.takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,48}")) } ?: "round6"
        val timeoutMs = args.getString("timeoutMs")?.toLongOrNull()?.coerceIn(60_000L, 1_800_000L) ?: 900_000L
        val warmup = args.getString("warmup") != "0"
        val wanted = args.getString("ids")?.split(",")?.filter { it.isNotBlank() }?.toSet()
        val benchDir = File(target.getExternalFilesDir(null), "benchmark").apply { mkdirs() }
        val corpusFile = File(benchDir, "eval-corpus.json")
        assertTrue("Missing corpus: $corpusFile", corpusFile.isFile)
        val corpus = JSONObject(corpusFile.readText(Charsets.UTF_8))
        val documents = corpus.getJSONArray("documents")
        val reportFile = File(benchDir, "tts-longform-$tag.json")
        val report = JSONObject()
            .put("tag", tag)
            .put("startedAt", System.currentTimeMillis())
            .put("corpusVersion", corpus.optString("version"))
            .put("device", JSONObject().put("model", Build.MODEL).put("device", Build.DEVICE)
                .put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT).put("abi", Build.SUPPORTED_ABIS.joinToString(",")))
            .put("timeoutMs", timeoutMs)
            .put("warmup", warmup)
        val results = JSONArray().put(JSONObject.NULL) // replaced below; allocated explicitly for clarity
        results.remove(0)
        report.put("results", results)
        val nativeDir = target.applicationInfo.nativeLibraryDir
        report.put("nativeLibraryDir", nativeDir)
        report.put("nativeOnnxRuntimeSha256", sha256(File(nativeDir, "libonnxruntime.so")))
        try {
            val pi = target.packageManager.getPackageInfo(target.packageName, 0)
            report.put("packageVersionName", pi.versionName ?: "")
            @Suppress("DEPRECATION") report.put("packageLastUpdateTime", pi.lastUpdateTime)
        } catch (_: Throwable) {}
        val am = target.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val tts = TtsClient(target)
        try {
            val deadline = SystemClock.elapsedRealtime() + 120_000
            while (!tts.isReady() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(250)
            assertTrue("TTS not ready: ${tts.status()}", tts.isReady())
            Thread.sleep(1500)
            val warmups = JSONArray()
            if (warmup) {
                for (text in listOf("你好，这是长文本压力测试的预热。", "This is a warm-up for the long-form stress test.")) {
                    val started = SystemClock.elapsedRealtime()
                    var samples = 0L
                    try {
                        tts.generate(text, 1.0f, { true }, timeoutMs = 120_000) { samples += it.size }
                        warmups.put(JSONObject().put("text", text).put("samples", samples).put("ms", SystemClock.elapsedRealtime() - started))
                    } catch (error: Throwable) {
                        warmups.put(JSONObject().put("text", text).put("error", error.toString()))
                    }
                }
            }
            report.put("warmupResults", warmups)
            reportFile.writeText(report.toString(2), Charsets.UTF_8)
            var ran = 0
            for (index in 0 until documents.length()) {
                val doc = documents.getJSONObject(index)
                val id = doc.getString("id")
                if (wanted != null && id !in wanted) continue
                val text = doc.getString("text")
                val info = am.getProcessMemoryInfo(intArrayOf(android.os.Process.myPid())).firstOrNull()
                val result = JSONObject()
                    .put("id", id).put("language", doc.optString("language")).put("genre", doc.optString("genre"))
                    .put("order", index).put("textChars", text.length).put("nonWhitespace", text.filterNot { it.isWhitespace() }.length)
                    .put("pssBeforeKb", info?.totalPss ?: -1).put("availMemBeforeKb", availMemKb(am))
                    .put("thermalBefore", readThermals())
                val chunks = JSONArray()
                val started = SystemClock.elapsedRealtime()
                var samples = 0L
                var chunkCount = 0
                var minChunk = Int.MAX_VALUE
                var maxChunk = 0
                var peak = 0f
                var sumSquares = 0.0
                var nonFinite = 0L
                var clipped = 0L
                var maxJump = 0f
                var previous = Float.NaN
                var thermalDuring = ""
                var errorText: String? = null
                try {
                    tts.generate(text, 1.0f, { true }, timeoutMs = timeoutMs) { chunk ->
                        val at = SystemClock.elapsedRealtime() - started
                        chunkCount++
                        val n = chunk.size
                        samples += n
                        if (n < minChunk) minChunk = n
                        if (n > maxChunk) maxChunk = n
                        var localPeak = 0f
                        var localJump = 0f
                        for (s in chunk) {
                            if (!s.isFinite()) {
                                nonFinite++
                                previous = s
                                continue
                            }
                            val a = abs(s)
                            if (a > localPeak) localPeak = a
                            if (a >= 0.99f) clipped++
                            sumSquares += s.toDouble() * s.toDouble()
                            if (previous.isFinite()) {
                                val jump = abs(s - previous)
                                if (jump > localJump) localJump = jump
                            }
                            previous = s
                        }
                        if (localPeak > peak) peak = localPeak
                        if (localJump > maxJump) maxJump = localJump
                        thermalDuring = readThermals()
                        chunks.put(JSONObject().put("index", chunkCount).put("atMs", at).put("samples", n))
                    }
                } catch (error: Throwable) {
                    errorText = error.javaClass.simpleName + ": " + (error.message ?: "")
                }
                val elapsed = SystemClock.elapsedRealtime() - started
                val audioMs = samples * 1000.0 / 16000.0
                // Simulate a gapless player starting on the very first delivered chunk. Any arrival
                // later than the already-buffered playback end is a hard starvation/silence gap.
                var playEndMs = -1.0
                var totalStarvedMs = 0.0
                var maxGapMs = 0.0
                var hardGapsOver250Ms = 0
                val gapList = ArrayList<Double>()
                for (ci in 0 until chunks.length()) {
                    val c = chunks.getJSONObject(ci)
                    val at = c.getLong("atMs").toDouble()
                    val dur = c.getInt("samples") * 1000.0 / 16000.0
                    if (playEndMs < 0.0) {
                        playEndMs = at + dur
                    } else if (at > playEndMs) {
                        val gap = at - playEndMs
                        gapList.add(gap)
                        totalStarvedMs += gap
                        if (gap > maxGapMs) maxGapMs = gap
                        if (gap > 250.0) hardGapsOver250Ms++
                        playEndMs = at + dur
                    } else {
                        playEndMs += dur
                    }
                }
                val sortedGaps = gapList.sorted()
                fun percentile(p: Double): Double = if (sortedGaps.isEmpty()) 0.0 else sortedGaps[((sortedGaps.size - 1) * p).toInt()]
                val infoAfter = am.getProcessMemoryInfo(intArrayOf(android.os.Process.myPid())).firstOrNull()
                result.put("synthesisMs", elapsed)
                    .put("firstChunkMs", (chunks.optJSONObject(0)?.optLong("atMs") ?: -1L))
                    .put("samples", samples).put("audioMs", audioMs).put("rtf", if (audioMs > 0) elapsed / audioMs else -1.0)
                    .put("chunks", chunkCount).put("minChunkSamples", if (chunkCount > 0) minChunk else 0).put("maxChunkSamples", maxChunk)
                    .put("peak", peak.toDouble()).put("rms", if (samples > 0) sqrt(sumSquares / samples) else 0.0)
                    .put("nonFinite", nonFinite).put("clipped99", clipped).put("maxAdjacentJump", maxJump.toDouble())
                    .put("audibleFirstFeedbackMs", (chunks.optJSONObject(0)?.optLong("atMs") ?: -1L))
                    .put("audibleHardGapP50Ms", percentile(0.50)).put("audibleHardGapP95Ms", percentile(0.95))
                    .put("audibleHardGapMaxMs", maxGapMs).put("audibleHardGapCount", gapList.size)
                    .put("hardGapsOver250Ms", hardGapsOver250Ms).put("totalStarvedMs", totalStarvedMs)
                    .put("audioTrackUnderruns", hardGapsOver250Ms)
                    .put("pssAfterKb", infoAfter?.totalPss ?: -1).put("availMemAfterKb", availMemKb(am))
                    .put("thermalDuring", thermalDuring).put("thermalAfter", readThermals()).put("chunkTimelineHead", chunks)
                if (errorText != null) result.put("error", errorText)
                results.put(result)
                ran++
                report.put("completedDocuments", ran).put("lastFinishedAt", System.currentTimeMillis())
                reportFile.writeText(report.toString(2), Charsets.UTF_8)
                Thread.sleep(1000)
            }
            report.put("finishedAt", System.currentTimeMillis()).put("complete", true)
            reportFile.writeText(report.toString(2), Charsets.UTF_8)
        } finally {
            tts.close()
        }
    }

    private fun sha256(file: File): String {
        if (!file.isFile) return "missing"
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { String.format(Locale.US, "%02X", it) }
    }

    private fun availMemKb(am: ActivityManager): Long {
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.availMem / 1024
    }

    /** Returns comma-separated raw millidegree readings that the untrusted app uid can read. */
    private fun readThermals(): String {
        val values = ArrayList<String>()
        for (i in 0..9) {
            try {
                val f = File("/sys/class/thermal/thermal_zone$i/temp")
                if (f.canRead()) values.add(f.readText().trim())
            } catch (_: Throwable) {}
        }
        return values.joinToString(",")
    }
}
