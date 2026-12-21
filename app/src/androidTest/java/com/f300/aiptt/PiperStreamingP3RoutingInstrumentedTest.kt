package com.f300.aiptt

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.f300.aiptt.PiperStreamingP2Support.Evidence
import com.f300.aiptt.PiperStreamingP2Support.captureReply
import com.f300.aiptt.PiperStreamingP2Support.diagnostics
import com.f300.aiptt.PiperStreamingP2Support.lastOutcome
import com.f300.aiptt.PiperStreamingP2Support.metrics
import com.f300.aiptt.PiperStreamingP2Support.play
import com.f300.aiptt.PiperStreamingP2Support.timingJson
import com.f300.aiptt.PiperStreamingP2Support.waitReady
import com.f300.aiptt.piperstream.PiperFrameBudget
import com.f300.aiptt.piperstream.PiperStreamingNative
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P3 production-seam verification for the two safety changes:
 *  - MODE_STREAMING is now per-utterance safe-auto: actual single chunk only for streaming,
 *    every multi-chunk utterance uses the exact whole-utterance reference route.
 *  - utterances predicted clearly over the validated frame budget go straight to the real
 *    production OfflineTts fallback without running the candidate encoder.
 */
@RunWith(AndroidJUnit4::class)
class PiperStreamingP3RoutingInstrumentedTest {
    @Test
    fun safeRoutingAndPreEncoderFallback() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val tag = args.getString("tag") ?: "p3-routing"
        val target = instrumentation.targetContext
        val ev = Evidence(target, tag)
        val client = TtsClient(target)
        val captures = JSONArray()
        try {
            waitReady(client)
            client.setPiperStreamingTestThermal(Double.NaN, Double.NaN)
            client.setPiperStreamingTestFault(PiperStreamingHost.FAULT_NONE)
            client.configurePiperStreaming(PiperStreamingHost.MODE_OFF)
            val offDiag = diagnostics(client)
            ev.check(
                "default_off_does_not_attach_candidate",
                offDiag.getInt("mode") == PiperStreamingHost.MODE_OFF &&
                    !offDiag.getBoolean("controllerAttached") && offDiag.getJSONArray("outcomeHistory").length() == 0,
                offDiag.toString(),
            )
            client.configurePiperStreaming(PiperStreamingHost.MODE_STREAMING)
            val preload = JSONObject(client.preloadPiperStreaming())
            ev.root.put("suite", "p3-routing")
            ev.root.put("preload", preload)
            ev.root.put("deviceModel", android.os.Build.MODEL)
            ev.check("safe_auto_preload_ready", preload.getString("state") == "READY", preload.toString())

            fun record(id: String, reply: PiperStreamingP2Support.CapturedReply, outcome: JSONObject?, extra: JSONObject = JSONObject()) {
                val m = outcome?.optJSONObject("metrics")
                val raw = reply.rawSamples
                val entry = JSONObject()
                    .put("id", id)
                    .put("outcome", outcome)
                    .put("rawChunks", reply.raw.size)
                    .put("floatChunks", reply.floats.size)
                    .put("rawSamples", raw.size)
                    .put("rawRms", if (raw.isNotEmpty()) PiperStreamingP2Support.rmsShort(raw) else JSONObject.NULL)
                    .put("rawPeak", if (raw.isNotEmpty()) PiperStreamingP2Support.peakShort(raw) else JSONObject.NULL)
                    .put("rawArrivalMs", JSONArray(reply.raw.map { it.atMs }))
                    .put("floatArrivalMs", JSONArray(reply.floats.map { it.atMs }))
                    .put("floatRms", if (reply.floatSamples.isNotEmpty()) PiperStreamingP2Support.rmsFloat(reply.floatSamples) else JSONObject.NULL)
                    .put("metrics", m)
                    .put("extra", extra)
                captures.put(entry)
                ev.root.put("captures", captures)
                ev.write()
            }

            // 1. Actual single chunk: immediate exact streaming PCM16, no float fallback.
            val weather = captureReply(client, PiperStreamingP2Support.WEATHER)
            val weatherOutcome = lastOutcome(diagnostics(client))
            val weatherMetrics = weatherOutcome?.let { metrics(it) }
            record("weather_single", weather, weatherOutcome)
            ev.check(
                "single_chunk_uses_exact_streaming_route",
                weatherOutcome?.getString("status") == "COMPLETED" &&
                    weatherMetrics?.getLong("chunksDecoded") == 1L &&
                    weatherMetrics.getLong("chunksDelivered") == 1L &&
                    weatherMetrics.getInt("effectiveMode") == PiperStreamingNative.MODE_STREAMING &&
                    weatherMetrics.getLong("frames") in 1L..272L,
                weatherOutcome.toString(),
            )
            ev.check(
                "single_chunk_is_final_raw_pcm16_with_exact_gain",
                weather.raw.size == 1 && weather.floats.isEmpty() &&
                    weather.rawSamples.size.toLong() == weatherMetrics!!.getLong("frames") * 256L &&
                    PiperStreamingP2Support.rmsShort(weather.rawSamples) in 0.132..0.138,
                "rms=${PiperStreamingP2Support.rmsShort(weather.rawSamples)}",
            )

            // 2. Multi-chunk requests must never use the frozen first-chunk estimate again.
            for ((name, text) in listOf("hello" to PiperStreamingP2Support.TWO_CHUNK, "date" to PiperStreamingP2Support.EVALUATION_TEXTS.getValue("en_date"))) {
                val reply = captureReply(client, text)
                val outcome = lastOutcome(diagnostics(client))
                val m = outcome?.let { metrics(it) }
                record("${name}_multi", reply, outcome)
                val rms = PiperStreamingP2Support.rmsShort(reply.rawSamples)
                ev.check(
                    "${name}_multi_routes_to_reference",
                    outcome?.getString("status") == "COMPLETED" &&
                        m?.getInt("effectiveMode") == PiperStreamingNative.MODE_REFERENCE &&
                        m.getLong("frames") in 273L..688L &&
                        m.getLong("chunksDecoded") == 2L && m.getLong("chunksDelivered") == 2L,
                    outcome.toString(),
                )
                ev.check(
                    "${name}_reference_raw_pcm16_exact_gain",
                    reply.floats.isEmpty() && reply.raw.size == 2 &&
                        reply.rawSamples.size.toLong() == m!!.getLong("frames") * 256L &&
                        rms in 0.132..0.138 && PiperStreamingP2Support.peakShort(reply.rawSamples) <= 27_852,
                    "rms=$rms peak=${PiperStreamingP2Support.peakShort(reply.rawSamples)}",
                )
                ev.check(
                    "${name}_reference_both_chunks_arrive_together_after_decode",
                    reply.raw[1].atMs - reply.raw[0].atMs < 500L &&
                        reply.raw[0].atMs >= m!!.getDouble("firstPcmAtMs") * 0.8,
                    "arrival=${reply.raw.map { it.atMs }} firstPcmAtMs=${m!!.getDouble("firstPcmAtMs")}",
                )
            }

            // 3. Real AudioTrack on the previously underrunning two-chunk date utterance.
            val played = play(client, PiperStreamingP2Support.EVALUATION_TEXTS.getValue("en_date"))
            val playbackOutcome = lastOutcome(diagnostics(client))
            val playbackMetrics = playbackOutcome?.let { metrics(it) }
            val playedPcm = played.rawSamples
            val playedRms = PiperStreamingP2Support.rmsShort(playedPcm)
            val timings = JSONArray()
            for (timing in played.timings) timings.put(timingJson(timing, played.startedAtMs))
            ev.root.put(
                "datePlayback",
                JSONObject()
                    .put("outcome", played.outcome)
                    .put("firstAudioAtMs", played.firstAudioAtMs)
                    .put("finishedAtMs", played.finishedAtMs)
                    .put("finalUnderruns", played.finalUnderruns)
                    .put("rawChunks", played.rawChunks.size)
                    .put("rawSamples", playedPcm.size)
                    .put("rms", playedRms)
                    .put("peak", PiperStreamingP2Support.peakShort(playedPcm))
                    .put("timings", timings)
                    .put("lastOutcome", playbackOutcome),
            )
            ev.check(
                "date_real_audiotrack_finished_via_reference",
                played.outcome == "finished:true" && playbackMetrics?.getInt("effectiveMode") == PiperStreamingNative.MODE_REFERENCE &&
                    played.rawChunks.size == 2,
                played.outcome,
            )
            ev.check(
                "date_real_audiotrack_zero_underruns",
                played.finalUnderruns == 0 && played.timings.all { !it.starvedBeforeWrite && it.rawPcm16 },
                "underruns=${played.finalUnderruns} timings=$timings",
            )
            ev.check(
                "date_real_audiotrack_exact_gain",
                playedRms in 0.132..0.138 && playedPcm.size.toLong() == playbackMetrics!!.getLong("frames") * 256L,
                "rms=$playedRms",
            )

            // 4. F>688 prediction: real OfflineTts fallback directly, with no candidate metrics.
            val digitsText = PiperStreamingP2Support.EVALUATION_TEXTS.getValue("en_digits")
            val before = diagnostics(client)
            val candidateStarted = SystemClock.elapsedRealtime()
            val digits = captureReply(client, digitsText)
            val candidateElapsed = SystemClock.elapsedRealtime() - candidateStarted
            val after = diagnostics(client)
            val digitsOutcome = lastOutcome(after)
            record("digits_pre_encoder_fallback", digits, digitsOutcome, JSONObject().put("wallMs", candidateElapsed))
            ev.check(
                "digits_predicted_over_budget_skips_encoder",
                digitsOutcome?.getString("status") == "FALLBACK_COMPLETED" &&
                    digitsOutcome.getString("reason").startsWith("pre_encoder_frame_guard:") &&
                    digitsOutcome.isNull("metrics") && digits.raw.isEmpty() && digits.floats.isNotEmpty(),
                digitsOutcome.toString(),
            )
            ev.check(
                "digits_direct_fallback_uses_real_production_voice",
                after.getLong("fallbackCompleted") == before.getLong("fallbackCompleted") + 1L &&
                    after.getLong("completed") == before.getLong("completed") &&
                    after.getLong("fallbackSamples") > 0L && after.getLong("fallbackMs") > 0L &&
                    PiperStreamingP2Support.rmsFloat(digits.floatSamples) > 0.02,
                "fallbackSamples=${after.getLong("fallbackSamples")} fallbackMs=${after.getLong("fallbackMs")}",
            )

            // 5. Same production OFF sentence as timing baseline. Direct fallback must not pay
            //    the old encoder detour (P2 opt-in took 20.9-22.3 s versus OFF ~19.1 s).
            client.configurePiperStreaming(PiperStreamingHost.MODE_OFF)
            val baselineStarted = SystemClock.elapsedRealtime()
            val baseline = captureReply(client, digitsText)
            val baselineElapsed = SystemClock.elapsedRealtime() - baselineStarted
            val baselineDiag = diagnostics(client)
            ev.root.put(
                "digitsTiming",
                JSONObject()
                    .put("candidateDirectFallbackMs", candidateElapsed)
                    .put("candidateOutcomeElapsedMs", digitsOutcome?.optLong("elapsedMs") ?: -1L)
                    .put("productionOffMs", baselineElapsed)
                    .put("differenceMs", candidateElapsed - baselineElapsed)
                    .put("outcomeVsOffWallDifferenceMs", (digitsOutcome?.optLong("elapsedMs") ?: -1L) - baselineElapsed)
                    .put("candidateFallbackMs", after.getLong("fallbackMs"))
                    .put("candidateRawChunks", digits.raw.size)
                    .put("candidateFloatChunks", digits.floats.size)
                    .put("offFloatChunks", baseline.floats.size)
                    .put("offRawChunks", baseline.raw.size)
                    .put("candidateOutcome", digitsOutcome)
                    .put("offDiagnosticsMode", baselineDiag.getInt("mode")),
            )
            ev.check(
                "production_off_still_float_only",
                baselineDiag.getInt("mode") == PiperStreamingHost.MODE_OFF &&
                    baseline.raw.isEmpty() && baseline.floats.isNotEmpty(),
                "offFloatChunks=${baseline.floats.size}",
            )
            ev.check(
                "direct_fallback_removes_encoder_detour",
                digitsOutcome != null && digitsOutcome.getLong("elapsedMs") <= baselineElapsed + 1_500L &&
                    candidateElapsed <= baselineElapsed + 4_000L,
                "candidateOutcome=${digitsOutcome?.optLong("elapsedMs")}ms candidateWall=${candidateElapsed}ms " +
                    "offWall=${baselineElapsed}ms fallbackMs=${after.getLong("fallbackMs")}",
            )
            ev.write()
            Log.i(TAG, "P3 routing checks=${ev.checks.length()} candidateDigitsMs=$candidateElapsed offDigitsMs=$baselineElapsed")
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
        private const val TAG = "F300P3Routing"
    }
}
