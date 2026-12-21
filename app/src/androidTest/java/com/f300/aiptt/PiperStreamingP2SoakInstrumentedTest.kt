package com.f300.aiptt

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.f300.aiptt.PiperStreamingP2Support.Evidence
import com.f300.aiptt.PiperStreamingP2Support.diagnostics
import com.f300.aiptt.PiperStreamingP2Support.lastOutcome
import com.f300.aiptt.PiperStreamingP2Support.metrics
import com.f300.aiptt.PiperStreamingP2Support.play
import com.f300.aiptt.PiperStreamingP2Support.timingJson
import com.f300.aiptt.PiperStreamingP2Support.waitReady
import com.f300.aiptt.PiperStreamingP2Support.writePcm16Wav
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * P2b long-stability soak: real production Binder/OfflineTts fallback/audio track with real T2
 * thermal sensors. Captures every played candidate PCM16 chunk and AudioTrack underrun count.
 *
 * Arguments: reps=<int> (13 sentences per rep), tag=<evidence directory>, mode=streaming|reference.
 */
@RunWith(AndroidJUnit4::class)
class PiperStreamingP2SoakInstrumentedTest {
    @Test
    fun runRealPlaybackSoak() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val reps = (args.getString("reps") ?: "3").toInt().coerceIn(1, 100)
        val mode = if (args.getString("mode") == "reference") {
            PiperStreamingHost.MODE_REFERENCE
        } else {
            PiperStreamingHost.MODE_STREAMING
        }
        val tag = args.getString("tag") ?: "soak-r$reps"
        val target = instrumentation.targetContext
        val ev = Evidence(target, tag)
        val client = TtsClient(target)
        val wavDir = File(ev.dir, "wav").apply { mkdirs() }
        val entries = JSONArray()
        var allFinished = true
        var allZeroUnderruns = true
        try {
            waitReady(client)
            client.setPiperStreamingTestThermal(Double.NaN, Double.NaN)
            client.setPiperStreamingTestFault(PiperStreamingHost.FAULT_NONE)
            client.configurePiperStreaming(PiperStreamingHost.MODE_OFF)
            client.configurePiperStreaming(mode)
            val preloaded = JSONObject(client.preloadPiperStreaming())
            ev.root.put("suite", "soak")
            ev.root.put("mode", mode)
            ev.root.put("reps", reps)
            ev.root.put("utterancesPlanned", reps * PiperStreamingP2Support.EVALUATION_TEXTS.size)
            ev.root.put("preload", preloaded)
            ev.root.put("deviceModel", android.os.Build.MODEL)
            ev.root.put("deviceApi", android.os.Build.VERSION.SDK_INT)
            ev.check("preload_ready", preloaded.getString("state") == "READY", preloaded.toString())
            ev.root.put("startDiagnostics", diagnostics(client))
            ev.write()

            val startedAll = SystemClock.elapsedRealtime()
            var seq = 0
            for (rep in 0 until reps) {
                for ((id, text) in PiperStreamingP2Support.EVALUATION_TEXTS) {
                    val historyBefore = diagnostics(client).optJSONArray("outcomeHistory")?.length() ?: 0
                    val result = play(client, text)
                    val diag = diagnostics(client)
                    val outcome = lastOutcome(diag)
                    val metrics = outcome?.let { metrics(it) }
                    val raw = result.rawSamples
                    val isRaw = result.timings.isNotEmpty() && result.timings.all { it.rawPcm16 }
                    val history = diag.optJSONArray("outcomeHistory") ?: JSONArray()
                    val outcomes = JSONArray()
                    val details = JSONArray()
                    val rawIterator = result.rawChunks.iterator()
                    var fallbackUtterances = 0
                    for (index in historyBefore until history.length()) {
                        val item = history.getJSONObject(index)
                        outcomes.put(item)
                        val m = item.optJSONObject("metrics")
                        val detail = JSONObject()
                            .put("status", item.getString("status"))
                            .put("reason", item.getString("reason"))
                            .put("elapsedMs", item.optLong("elapsedMs"))
                        if (m != null) {
                            detail.put("frames", m.getLong("frames"))
                                .put("chunksDecoded", m.getLong("chunksDecoded"))
                                .put("chunksDelivered", m.getLong("chunksDelivered"))
                                .put("gain", m.getDouble("gain"))
                                .put("encoderMs", m.getDouble("encoderMs"))
                                .put("decoderMs", m.getDouble("decoderMs"))
                                .put("totalMs", m.getDouble("totalMs"))
                                .put("firstPcmAtMs", m.getDouble("firstPcmAtMs"))
                            if (item.getString("status") == "COMPLETED") {
                                val group = ArrayList<ShortArray>()
                                repeat(m.getLong("chunksDelivered").toInt()) {
                                    if (rawIterator.hasNext()) group.add(rawIterator.next())
                                }
                                val utterancePcm = PiperStreamingP2Support.concatShort(group)
                                val durationMs = utterancePcm.size / 16.0
                                detail.put("pcmSamples", utterancePcm.size)
                                    .put("rms", PiperStreamingP2Support.rmsShort(utterancePcm))
                                    .put("peak", PiperStreamingP2Support.peakShort(utterancePcm))
                                    .put("nativeRtf", if (durationMs > 0.0) m.getDouble("totalMs") / durationMs else JSONObject.NULL)
                            } else if (item.getString("status") == "FALLBACK_COMPLETED") {
                                fallbackUtterances++
                            }
                        }
                        details.put(detail)
                    }
                    val finished = result.outcome == "finished:true"
                    allFinished = allFinished && finished
                    allZeroUnderruns = allZeroUnderruns && result.finalUnderruns == 0
                    val timings = JSONArray()
                    for (timing in result.timings) timings.put(timingJson(timing, result.startedAtMs))
                    val entry = JSONObject()
                        .put("seq", seq)
                        .put("id", id)
                        .put("rep", rep)
                        .put("outcome", result.outcome)
                        .put("firstAudioAtMs", result.firstAudioAtMs)
                        .put("finishedAtMs", result.finishedAtMs)
                        .put("rawPcm16", isRaw)
                        .put("rawChunks", result.rawChunks.size)
                        .put("rawSamples", raw.size)
                        .put("audioDurationMs", raw.size * 1000L / 16_000)
                        .put("finalUnderruns", result.finalUnderruns)
                        .put("timings", timings)
                        .put("cpuC", if (diag.has("cpuC")) diag.getDouble("cpuC") else JSONObject.NULL)
                        .put("batteryC", if (diag.has("batteryC")) diag.getDouble("batteryC") else JSONObject.NULL)
                        .put("governorLevel", diag.optString("governorLevel"))
                        .put("hostCompleted", diag.optLong("completed"))
                        .put("hostFallbackCompleted", diag.optLong("fallbackCompleted"))
                        .put("hostCancelled", diag.optLong("cancelled"))
                        .put("hostFailed", diag.optLong("failed"))
                        .put("lastOutcome", outcome)
                        .put("outcomes", outcomes)
                        .put("outcomeDetails", details)
                        .put("fallbackUtterances", fallbackUtterances)
                    if (raw.isNotEmpty()) {
                        val file = File(wavDir, "%03d_%s.r%d.wav".format(seq, id, rep))
                        writePcm16Wav(file, raw)
                        entry.put("path", "wav/${file.name}")
                            .put("rms", PiperStreamingP2Support.rmsShort(raw))
                            .put("peak", PiperStreamingP2Support.peakShort(raw))
                    }
                    entries.put(entry)
                    ev.root.put("entries", entries)
                    ev.root.put("completedCount", seq + 1)
                    ev.root.put("elapsedWallMs", SystemClock.elapsedRealtime() - startedAll)
                    ev.write()
                    Log.i(
                        TAG,
                        "SOAK seq=$seq id=$id r$rep outcome=${result.outcome} raw=${raw.size} " +
                            "underruns=${result.finalUnderruns} cpuC=${diag.optDouble("cpuC", Double.NaN)} " +
                            "batteryC=${diag.optDouble("batteryC", Double.NaN)} firstAudioMs=${result.firstAudioAtMs}",
                    )
                    seq++
                }
            }
            ev.root.put("totalWallMs", SystemClock.elapsedRealtime() - startedAll)
            ev.root.put("finalDiagnostics", diagnostics(client))
            ev.root.put("allFinished", allFinished)
            ev.root.put("allZeroUnderruns", allZeroUnderruns)
            ev.check("all_soak_utterances_finished", allFinished, "count=${entries.length()}")
            ev.check("all_soak_utterances_zero_underruns", allZeroUnderruns, "count=${entries.length()}")
            ev.write()
        } finally {
            runCatching { client.setPiperStreamingTestThermal(Double.NaN, Double.NaN) }
            runCatching { client.setPiperStreamingTestFault(PiperStreamingHost.FAULT_NONE) }
            runCatching { client.configurePiperStreaming(PiperStreamingHost.MODE_OFF) }
            runCatching { ev.root.put("restoredDiagnostics", diagnostics(client)) }
            runCatching { ev.write() }
            client.close()
        }
    }

    companion object {
        private const val TAG = "F300P2Soak"
    }
}
