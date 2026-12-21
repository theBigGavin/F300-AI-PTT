package com.f300.aiptt

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.f300.aiptt.PiperStreamingP2Support.Evidence
import com.f300.aiptt.PiperStreamingP2Support.captureReply
import com.f300.aiptt.PiperStreamingP2Support.diagnostics
import com.f300.aiptt.PiperStreamingP2Support.lastOutcome
import com.f300.aiptt.PiperStreamingP2Support.metrics
import com.f300.aiptt.PiperStreamingP2Support.waitReady
import com.f300.aiptt.PiperStreamingP2Support.writePcm16Wav
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * P2b capture harness. Runs in the production app id through the real :tts Binder, writes the
 * exact PCM that would be played to external evidence, and leaves production mode OFF.
 *
 * Arguments: suite={streaming|reference|baseline|fox_streaming|fox_reference|fox_baseline},
 * reps=<int>, tag=<evidence directory name>.
 */
@RunWith(AndroidJUnit4::class)
class PiperStreamingP2CaptureInstrumentedTest {
    @Test
    fun captureCorpus() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val suite = args.getString("suite") ?: "streaming"
        val reps = (args.getString("reps") ?: "3").toInt().coerceIn(1, 100)
        val tag = args.getString("tag") ?: "capture-$suite-r$reps"
        val target = instrumentation.targetContext
        val ev = Evidence(target, tag)
        val client = TtsClient(target)
        val wavDir = File(ev.dir, "wav").apply { mkdirs() }
        val entries = JSONArray()
        try {
            waitReady(client)
            client.setPiperStreamingTestThermal(Double.NaN, Double.NaN)
            client.setPiperStreamingTestFault(PiperStreamingHost.FAULT_NONE)
            client.configurePiperStreaming(PiperStreamingHost.MODE_OFF)

            val selected: List<Pair<String, String>>
            val mode: Int
            when (suite) {
                "streaming", "reference", "baseline" -> {
                    selected = PiperStreamingP2Support.EVALUATION_TEXTS.map { it.key to it.value }
                    mode = when (suite) {
                        "streaming" -> PiperStreamingHost.MODE_STREAMING
                        "reference" -> PiperStreamingHost.MODE_REFERENCE
                        else -> PiperStreamingHost.MODE_OFF
                    }
                }
                "fox_streaming", "fox_reference", "fox_baseline" -> {
                    selected = listOf("en_fox" to PiperStreamingP2Support.EVALUATION_TEXTS.getValue("en_fox"))
                    mode = when (suite) {
                        "fox_streaming" -> PiperStreamingHost.MODE_STREAMING
                        "fox_reference" -> PiperStreamingHost.MODE_REFERENCE
                        else -> PiperStreamingHost.MODE_OFF
                    }
                }
                else -> throw IllegalArgumentException("unknown suite $suite")
            }
            ev.root.put("suite", suite)
            ev.root.put("reps", reps)
            ev.root.put("mode", mode)
            ev.root.put("modeName", modeName(mode))
            ev.root.put("deviceModel", android.os.Build.MODEL)
            ev.root.put("deviceApi", android.os.Build.VERSION.SDK_INT)
            ev.write()

            if (mode != PiperStreamingHost.MODE_OFF) {
                client.configurePiperStreaming(mode)
                val preloaded = JSONObject(client.preloadPiperStreaming())
                ev.root.put("preload", preloaded)
                ev.check("preload_ready", preloaded.getString("state") == "READY", preloaded.toString())
                ev.write()
            }

            val runStarted = android.os.SystemClock.elapsedRealtime()
            for (rep in 0 until reps) {
                for ((id, text) in selected) {
                    val started = android.os.SystemClock.elapsedRealtime()
                    val historyBefore = diagnostics(client).optJSONArray("outcomeHistory")?.length() ?: 0
                    val reply = captureReply(client, text)
                    val elapsed = android.os.SystemClock.elapsedRealtime() - started
                    val diag = diagnostics(client)
                    val entry = JSONObject()
                        .put("id", id)
                        .put("rep", rep)
                        .put("text", text)
                        .put("elapsedMs", elapsed)
                        .put("rawChunks", reply.raw.size)
                        .put("floatChunks", reply.floats.size)
                    val file = File(wavDir, "$id.r$rep.wav")
                    if (mode == PiperStreamingHost.MODE_OFF) {
                        val pcm = reply.finalPcm16
                        writePcm16Wav(file, pcm)
                        entry.put("path", "wav/${file.name}")
                            .put("samples", pcm.size)
                            .put("rms", PiperStreamingP2Support.rmsShort(pcm))
                            .put("peak", PiperStreamingP2Support.peakShort(pcm))
                            .put("source", "production_sherpa_fp32_float_prepared")
                    } else {
                        // What the user actually hears in opt-in mode: final PCM16 from the
                        // candidate for COMPLETED utterances, and prepared real OfflineTts
                        // float audio for utterances the candidate routed to FALLBACK.
                        val pcm = reply.finalPcm16
                        writePcm16Wav(file, pcm)
                        val history = diag.optJSONArray("outcomeHistory") ?: JSONArray()
                        val outcomes = JSONArray()
                        var nativeTotalMs = 0.0
                        var deliveredChunks = 0
                        var decodedChunks = 0
                        var frames = 0L
                        var completedUtterances = 0
                        var fallbackUtterances = 0
                        var allOutcomesValid = true
                        val details = JSONArray()
                        val rawIterator = reply.raw.iterator()
                        for (index in historyBefore until history.length()) {
                            val outcome = history.getJSONObject(index)
                            outcomes.put(outcome)
                            when (outcome.getString("status")) {
                                "COMPLETED" -> completedUtterances++
                                "FALLBACK_COMPLETED" -> fallbackUtterances++
                                else -> allOutcomesValid = false
                            }
                            val metrics = outcome.optJSONObject("metrics")
                            val detail = JSONObject()
                                .put("status", outcome.getString("status"))
                                .put("reason", outcome.getString("reason"))
                                .put("elapsedMs", outcome.optLong("elapsedMs"))
                            if (metrics != null) {
                                nativeTotalMs += metrics.getDouble("totalMs")
                                deliveredChunks += metrics.getLong("chunksDelivered").toInt()
                                decodedChunks += metrics.getLong("chunksDecoded").toInt()
                                frames += metrics.getLong("frames")
                                detail.put("frames", metrics.getLong("frames"))
                                    .put("chunksDecoded", metrics.getLong("chunksDecoded"))
                                    .put("chunksDelivered", metrics.getLong("chunksDelivered"))
                                    .put("gain", metrics.getDouble("gain"))
                                    .put("encoderMs", metrics.getDouble("encoderMs"))
                                    .put("decoderMs", metrics.getDouble("decoderMs"))
                                    .put("totalMs", metrics.getDouble("totalMs"))
                                    .put("firstPcmAtMs", metrics.getDouble("firstPcmAtMs"))
                                if (outcome.getString("status") == "COMPLETED") {
                                    val group = ArrayList<ShortArray>()
                                    repeat(metrics.getLong("chunksDelivered").toInt()) {
                                        if (rawIterator.hasNext()) group.add(rawIterator.next().samples)
                                    }
                                    val utterancePcm = PiperStreamingP2Support.concatShort(group)
                                    val utteranceDurationMs = utterancePcm.size / 16.0
                                    detail.put("pcmSamples", utterancePcm.size)
                                        .put("rms", PiperStreamingP2Support.rmsShort(utterancePcm))
                                        .put("peak", PiperStreamingP2Support.peakShort(utterancePcm))
                                        .put("nativeRtf", if (utteranceDurationMs > 0.0) metrics.getDouble("totalMs") / utteranceDurationMs else JSONObject.NULL)
                                }
                            }
                            details.put(detail)
                        }
                        val source = when {
                            reply.raw.isNotEmpty() && reply.floats.isEmpty() -> "candidate_final_pcm16"
                            reply.raw.isEmpty() && reply.floats.isNotEmpty() -> "real_fallback_float_prepared"
                            else -> "mixed_candidate_and_real_fallback"
                        }
                        val durationMs = pcm.size / 16.0
                        entry.put("path", "wav/${file.name}")
                            .put("samples", pcm.size)
                            .put("rms", PiperStreamingP2Support.rmsShort(pcm))
                            .put("peak", PiperStreamingP2Support.peakShort(pcm))
                            .put("arrivalMs", JSONArray(reply.raw.map { it.atMs }))
                            .put("chunkSamples", JSONArray(reply.raw.map { it.samples.size }))
                            .put("source", source)
                            .put("outcomes", outcomes)
                            .put("outcomeDetails", details)
                            .put("utteranceCount", outcomes.length())
                            .put("completedUtterances", completedUtterances)
                            .put("fallbackUtterances", fallbackUtterances)
                            .put("frames", frames)
                            .put("chunksDecoded", decodedChunks)
                            .put("chunksDelivered", deliveredChunks)
                            .put("nativeTotalMs", nativeTotalMs)
                            .put("audioDurationMs", durationMs)
                            .put("nativeRtf", nativeTotalMs / durationMs)
                            .put("elapsedRtf", elapsed / durationMs)
                        if (outcomes.length() == 0 || pcm.isEmpty() || !allOutcomesValid || reply.raw.size != deliveredChunks) {
                            ev.write()
                            throw AssertionError("$id r$rep candidate mismatch: outcomes=$outcomes samples=${pcm.size} raw=${reply.raw.size} delivered=$deliveredChunks")
                        }
                    }
                    entries.put(entry)
                    ev.root.put("entries", entries)
                    ev.write()
                    Log.i(TAG, "CAPTURE suite=$suite id=$id rep=$rep samples=${entry.getInt("samples")} elapsedMs=$elapsed")
                }
            }
            ev.root.put("captureWallMs", android.os.SystemClock.elapsedRealtime() - runStarted)
            ev.root.put("finalDiagnostics", diagnostics(client))
            ev.write()
        } finally {
            runCatching { client.setPiperStreamingTestThermal(Double.NaN, Double.NaN) }
            runCatching { client.setPiperStreamingTestFault(PiperStreamingHost.FAULT_NONE) }
            runCatching { client.configurePiperStreaming(PiperStreamingHost.MODE_OFF) }
            runCatching { ev.write() }
            client.close()
        }
    }

    private fun modeName(mode: Int): String = when (mode) {
        PiperStreamingHost.MODE_STREAMING -> "streaming"
        PiperStreamingHost.MODE_REFERENCE -> "reference"
        else -> "off"
    }

    companion object {
        private const val TAG = "F300P2Capture"
    }
}
