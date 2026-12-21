package com.f300.aiptt

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.f300.aiptt.PiperStreamingP2Support.Evidence
import com.f300.aiptt.PiperStreamingP2Support.MIXED
import com.f300.aiptt.PiperStreamingP2Support.TWO_CHUNK
import com.f300.aiptt.PiperStreamingP2Support.WEATHER
import com.f300.aiptt.PiperStreamingP2Support.captureReply
import com.f300.aiptt.PiperStreamingP2Support.diagnostics
import com.f300.aiptt.PiperStreamingP2Support.lastOutcome
import com.f300.aiptt.PiperStreamingP2Support.metrics
import com.f300.aiptt.PiperStreamingP2Support.play
import com.f300.aiptt.PiperStreamingP2Support.timingJson
import com.f300.aiptt.PiperStreamingP2Support.waitReady
import com.f300.aiptt.PiperStreamingP2Support.writePcm16Wav
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Ignore
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * P2a real-seam verification inside the production app id and :tts process.
 *
 * Every candidate action goes through TtsClient -> Binder -> TtsEngineService -> JNI or real
 * OfflineTts fallback -> Binder -> SpeechPlayer -> AudioTrack. Debug-only hooks force failure
 * and thermal paths; the default production mode is OFF and is restored in finally.
 *
 * Historical P2 evidence is preserved under verification/tts-eval-2026-12-21/p2-integration.
 * The test itself is not rerun on P3: it asserts the removed estimated two-chunk streaming
 * path and the old 70/78/85 C synthetic thermal ladder. See PiperStreamingP3* for the current
 * safe-auto routing, pre-encoder fallback and calibrated thermal contract.
 */
@Ignore("Historical P2 assertions: estimated two-chunk streaming and old thermal ladder were removed by P3")
@RunWith(AndroidJUnit4::class)
class PiperStreamingP2SeamInstrumentedTest {
    @Test
    fun realProductionSeams() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val ev = Evidence(target, "p2a-seams")
        val client = TtsClient(target)
        try {
            waitReady(client)
            client.setPiperStreamingTestThermal(Double.NaN, Double.NaN)
            client.setPiperStreamingTestFault(PiperStreamingHost.FAULT_NONE)
            client.configurePiperStreaming(PiperStreamingHost.MODE_OFF)

            // 1. Default production path: float only, candidate host never attached.
            val offDiag = diagnostics(client)
            ev.check(
                "default_mode_is_off",
                offDiag.getInt("mode") == PiperStreamingHost.MODE_OFF &&
                    offDiag.getString("state") == "OFF" &&
                    !offDiag.getBoolean("controllerAttached"),
                offDiag.toString(),
            )
            val off = captureReply(client, WEATHER)
            ev.check("default_path_emits_float_only", off.raw.isEmpty() && off.floatSamples.isNotEmpty())
            ev.check("default_path_has_no_candidate_outcome", lastOutcome(diagnostics(client)) == null)
            writePcm16Wav(File(ev.dir, "off_weather.wav"), PcmPlayback.prepare(off.floatSamples, 16_000))
            ev.root.put("defaultOff", JSONObject()
                .put("diagnostics", offDiag)
                .put("floatSamples", off.floatSamples.size)
                .put("rawChunks", off.raw.size))
            val offPlayback = play(client, WEATHER)
            ev.check("default_off_real_audio_track_uses_float_path",
                offPlayback.outcome == "finished:true" && offPlayback.timings.isNotEmpty() &&
                    offPlayback.timings.all { !it.rawPcm16 } && offPlayback.rawChunks.isEmpty() &&
                    offPlayback.finalUnderruns == 0,
                "outcome=${offPlayback.outcome} timings=${offPlayback.timings.map { "${it.samples}/${it.rawPcm16}" }} underruns=${offPlayback.finalUnderruns}")
            ev.root.put("playDefaultOff", playbackJson(offPlayback))
            ev.write()

            // 2. Enable the opt-in candidate only through the local Binder and preload it.
            client.configurePiperStreaming(PiperStreamingHost.MODE_STREAMING)
            val idle = diagnostics(client)
            ev.check(
                "streaming_selected_without_eager_preload",
                idle.getInt("mode") == PiperStreamingHost.MODE_STREAMING &&
                    idle.getString("state") == "IDLE" &&
                    idle.getBoolean("controllerAttached") &&
                    idle.getLong("preloadMs") == -1L,
                idle.toString(),
            )
            val preloaded = JSONObject(client.preloadPiperStreaming())
            val warm = preloaded.optJSONObject("warmup")
            ev.check("streaming_preload_ready", preloaded.getString("state") == "READY" && warm != null, preloaded.toString())
            ev.check("streaming_warmup_ran_encoder_and_decoder", warm != null && warm.getDouble("encoderMs") > 0.0 &&
                warm.getDouble("decoderMs") > 0.0 && warm.getLong("frames") > 0 && warm.getLong("decoderSamples") > 0)
            ev.root.put("preloadStreaming", preloaded)
            ev.write()

            // 3. Real service single-chunk and two-chunk streaming PCM16.
            val weather = captureReply(client, WEATHER)
            val weatherDiag = diagnostics(client)
            val weatherOutcome = lastOutcome(weatherDiag)!!
            val weatherMetrics = metrics(weatherOutcome)!!
            val weatherPcm = weather.rawSamples
            ev.check("weather_raw_single_chunk", weather.raw.size == 1 && weather.floats.isEmpty(),
                "raw=${weather.raw.size} floats=${weather.floats.size}")
            ev.check("weather_completed_via_jni", weatherOutcome.getString("status") == "COMPLETED" &&
                weatherOutcome.getString("reason") == "ok", weatherOutcome.toString())
            ev.check("weather_single_block_route", weatherMetrics.getLong("frames") in 1..272 &&
                weatherMetrics.getLong("chunksDecoded") == 1L && weatherMetrics.getLong("chunksDelivered") == 1L,
                weatherMetrics.toString())
            ev.check("weather_pcm_length_matches_frames", weatherPcm.size.toLong() == weatherMetrics.getLong("frames") * 256L,
                "samples=${weatherPcm.size} frames=${weatherMetrics.getLong("frames")}")
            val weatherRms = PiperStreamingP2Support.rmsShort(weatherPcm)
            val weatherPeak = PiperStreamingP2Support.peakShort(weatherPcm)
            ev.check("weather_pcm_level_and_ceiling", weatherRms in 0.125..0.142 && weatherPeak <= 27_852,
                "rms=$weatherRms peak=$weatherPeak")
            writePcm16Wav(File(ev.dir, "stream_weather.wav"), weatherPcm)
            ev.root.put("streamWeather", JSONObject()
                .put("outcome", weatherOutcome)
                .put("arrivalMs", weather.raw[0].atMs)
                .put("rms", weatherRms)
                .put("peak", weatherPeak))

            val storm = captureReply(client, TWO_CHUNK)
            val stormDiag = diagnostics(client)
            val stormOutcome = lastOutcome(stormDiag)!!
            val stormMetrics = metrics(stormOutcome)!!
            val stormPcm = storm.rawSamples
            ev.check("storm_raw_two_chunks", storm.raw.size == 2 && storm.floats.isEmpty(),
                "raw=${storm.raw.size} floats=${storm.floats.size}")
            ev.check("storm_completed_via_jni", stormOutcome.getString("status") == "COMPLETED" &&
                stormOutcome.getString("reason") == "ok", stormOutcome.toString())
            ev.check("storm_two_block_route", stormMetrics.getLong("frames") in 273L..688L &&
                stormMetrics.getLong("chunksDecoded") == 2L && stormMetrics.getLong("chunksDelivered") == 2L &&
                storm.raw[0].samples.size == 176 * 256,
                "chunks=${storm.raw.map { it.samples.size }} metrics=$stormMetrics")
            ev.check("storm_pcm_length_matches_frames", stormPcm.size.toLong() == stormMetrics.getLong("frames") * 256L,
                "samples=${stormPcm.size} frames=${stormMetrics.getLong("frames")}")
            ev.check("storm_first_chunk_before_second_decode_completes",
                stormMetrics.getDouble("firstPcmAtMs") < stormMetrics.getDouble("totalMs") * 0.85,
                "firstPcmAtMs=${stormMetrics.getDouble("firstPcmAtMs")} totalMs=${stormMetrics.getDouble("totalMs")}")
            val stormRms = PiperStreamingP2Support.rmsShort(stormPcm)
            ev.check("storm_streaming_pcm_bounded", stormRms in 0.11..0.15 && PiperStreamingP2Support.peakShort(stormPcm) <= 27_852,
                "rms=$stormRms peak=${PiperStreamingP2Support.peakShort(stormPcm)}")
            writePcm16Wav(File(ev.dir, "stream_storm.wav"), stormPcm)
            ev.root.put("streamStorm", JSONObject()
                .put("outcome", stormOutcome)
                .put("arrivalMs", JSONArray(storm.raw.map { it.atMs }))
                .put("chunkSamples", JSONArray(storm.raw.map { it.samples.size }))
                .put("rms", stormRms)
                .put("peak", PiperStreamingP2Support.peakShort(stormPcm)))
            ev.write()

            // 4. Real AudioTrack through SpeechPlayer for single and two-chunk streaming.
            val playWeather = play(client, WEATHER)
            ev.check("weather_audio_track_finished", playWeather.outcome == "finished:true", playWeather.outcome)
            ev.check("weather_audio_track_used_final_pcm16",
                playWeather.timings.isNotEmpty() && playWeather.timings.all { it.rawPcm16 } &&
                    playWeather.rawSamples.isNotEmpty() && playWeather.rawSamples.size == playWeather.timings.sumOf { it.samples },
                "timings=${playWeather.timings.map { "${it.samples}/${it.rawPcm16}" }}")
            ev.check("weather_audio_track_zero_underruns", playWeather.finalUnderruns == 0,
                "underruns=${playWeather.finalUnderruns} starved=${playWeather.timings.map { it.starvedBeforeWrite }}")
            writePcm16Wav(File(ev.dir, "played_stream_weather.wav"), playWeather.rawSamples)
            ev.root.put("playStreamWeather", playbackJson(playWeather))

            val playStorm = play(client, TWO_CHUNK)
            val playStormDiag = diagnostics(client)
            val firstArrival = playStorm.timings.firstOrNull()?.let { it.synthesizedAtMs - playStorm.startedAtMs } ?: -1L
            val secondArrival = playStorm.timings.getOrNull(1)?.let { it.synthesizedAtMs - playStorm.startedAtMs } ?: -1L
            ev.check("storm_audio_track_finished", playStorm.outcome == "finished:true", playStorm.outcome)
            ev.check("storm_audio_track_used_two_final_chunks",
                playStorm.timings.size == 2 && playStorm.timings.all { it.rawPcm16 } &&
                    playStorm.rawChunks.size == 2 && playStorm.rawChunks[0].size == 176 * 256 &&
                    playStorm.rawSamples.size == playStorm.timings.sumOf { it.samples },
                "timings=${playStorm.timings.map { "${it.samples}/${it.rawPcm16}" }} raw=${playStorm.rawChunks.map { it.size }}")
            ev.check("storm_audio_track_starts_before_second_chunk_arrives",
                playStorm.firstAudioAtMs >= 0 && firstArrival >= 0 && secondArrival > playStorm.firstAudioAtMs &&
                    playStorm.firstAudioAtMs - firstArrival < 750,
                "firstArrival=$firstArrival firstAudio=${playStorm.firstAudioAtMs} secondArrival=$secondArrival")
            ev.check("storm_audio_track_zero_underruns", playStorm.finalUnderruns == 0,
                "underruns=${playStorm.finalUnderruns} timings=${playStorm.timings.map { "${it.underrunsBeforeWrite}->${it.underrunsAfterWrite}/${it.starvedBeforeWrite}" }}")
            ev.check("storm_audio_track_outcome_completed",
                lastOutcome(playStormDiag)?.getString("status") == "COMPLETED", playStormDiag.toString())
            writePcm16Wav(File(ev.dir, "played_stream_storm.wav"), playStorm.rawSamples)
            ev.root.put("playStreamStorm", playbackJson(playStorm))
            ev.write()

            // 5. Cancel an active two-chunk utterance after real playback starts.
            val beforeCancelId = lastOutcome(diagnostics(client))?.optLong("requestId") ?: 0L
            val cancelled = play(client, TWO_CHUNK, stopAfterStartMs = 150)
            // SpeechPlayer/TtsClient stop locally at once; the :tts worker reports its final
            // outcome only after the in-flight decoder returns. Wait for that controller result.
            val cancelDiag = waitForOutcomeAfter(client, beforeCancelId, 15_000L)
            val cancelOutcome = lastOutcome(cancelDiag)!!
            val cancelMetrics = metrics(cancelOutcome)
            ev.check("active_cancel_reports_not_finished", cancelled.outcome == "finished:false", cancelled.outcome)
            ev.check("active_cancel_played_only_first_chunk",
                cancelled.timings.size <= 1 && cancelled.timings.all { it.rawPcm16 } &&
                    cancelled.rawChunks.size == 1 && cancelled.rawChunks[0].size == 176 * 256,
                "timings=${cancelled.timings.size} raw=${cancelled.rawChunks.map { it.size }}")
            ev.check("active_cancel_controller_outcome",
                cancelOutcome.getString("status") == "CANCELLED" && cancelOutcome.getString("reason") == "user_cancelled" &&
                    // Native increments its callback-attempt counter before entering the JNI
                    // callback. If cancel lands during the second decoder run, that counter can
                    // reach 2 while the controller drops the second chunk (rawChunks stays 1).
                    cancelMetrics != null && cancelMetrics.getLong("chunksDecoded") in 1L..2L &&
                    cancelMetrics.getLong("chunksDelivered") in 1L..cancelMetrics.getLong("chunksDecoded"),
                cancelOutcome.toString())
            ev.check("active_cancel_finishes_promptly", cancelled.finishedAtMs - cancelled.stopRequestedAtMs < 3_000,
                "stopRequested=${cancelled.stopRequestedAtMs} finished=${cancelled.finishedAtMs}")
            ev.root.put("cancelPlayback", playbackJson(cancelled))
            ev.write()

            val afterCancel = captureReply(client, WEATHER)
            ev.check("worker_recovers_after_active_cancel",
                afterCancel.raw.isNotEmpty() && afterCancel.floats.isEmpty() &&
                    lastOutcome(diagnostics(client))?.getString("status") == "COMPLETED",
                diagnostics(client).toString())

            // 6. Real OfflineTts fallback after injected native init failure, including AudioTrack.
            client.setPiperStreamingTestFault(PiperStreamingHost.FAULT_NATIVE_INIT_FAIL)
            val failedInit = JSONObject(client.preloadPiperStreaming())
            ev.check("injected_native_init_failure_is_contained",
                failedInit.getString("state") == "FAILED" && failedInit.optJSONObject("warmup") == null,
                failedInit.toString())
            val nativeFallback = captureReply(client, WEATHER)
            val nativeFallbackDiag = diagnostics(client)
            val nativeFallbackOutcome = lastOutcome(nativeFallbackDiag)!!
            val nativeFallbackPcm = PcmPlayback.prepare(nativeFallback.floatSamples, 16_000)
            ev.check("native_init_failure_produces_real_fallback_audio",
                nativeFallback.raw.isEmpty() && nativeFallback.floatSamples.isNotEmpty() &&
                    nativeFallbackOutcome.getString("status") == "FALLBACK_COMPLETED" &&
                    nativeFallbackOutcome.getString("reason").startsWith("native_init_failed") &&
                    nativeFallbackDiag.getLong("fallbackSamples") > 0L && nativeFallbackDiag.getLong("fallbackMs") > 0L,
                "outcome=$nativeFallbackOutcome diag=$nativeFallbackDiag")
            ev.check("native_fallback_audio_is_voiced", PiperStreamingP2Support.rmsFloat(nativeFallback.floatSamples) > 0.02,
                "rms=${PiperStreamingP2Support.rmsFloat(nativeFallback.floatSamples)} samples=${nativeFallback.floatSamples.size}")
            writePcm16Wav(File(ev.dir, "fallback_native_init_weather.wav"), nativeFallbackPcm)
            ev.root.put("fallbackNativeInit", JSONObject()
                .put("preload", failedInit)
                .put("outcome", nativeFallbackOutcome)
                .put("diagnostics", nativeFallbackDiag)
                .put("floatSamples", nativeFallback.floatSamples.size))

            val playFallback = play(client, WEATHER)
            val playFallbackDiag = diagnostics(client)
            ev.check("native_fallback_plays_on_audio_track",
                playFallback.outcome == "finished:true" && playFallback.timings.isNotEmpty() &&
                    playFallback.timings.all { !it.rawPcm16 } && playFallback.rawChunks.isEmpty() &&
                    playFallback.finalUnderruns == 0,
                "outcome=${playFallback.outcome} timings=${playFallback.timings.map { "${it.samples}/${it.rawPcm16}" }} underruns=${playFallback.finalUnderruns}")
            ev.check("native_fallback_completed_twice", playFallbackDiag.getLong("fallbackCompleted") == 2L,
                playFallbackDiag.toString())
            ev.root.put("playFallbackNativeInit", playbackJson(playFallback))
            ev.write()

            // 7. Restore a valid controller, then exercise real thermal HOT/recovery/CRITICAL.
            client.setPiperStreamingTestFault(PiperStreamingHost.FAULT_NONE)
            val restored = JSONObject(client.preloadPiperStreaming())
            ev.check("valid_controller_restored_after_failure", restored.getString("state") == "READY", restored.toString())
            client.setPiperStreamingTestThermal(79.0, 25.0)
            val hot = captureReply(client, WEATHER)
            val hotDiag = diagnostics(client)
            val hotOutcome = lastOutcome(hotDiag)!!
            ev.check("thermal_hot_routes_to_real_fallback",
                hot.raw.isEmpty() && hot.floatSamples.isNotEmpty() &&
                    hotOutcome.getString("status") == "FALLBACK_COMPLETED" &&
                    hotOutcome.getString("reason") == "thermal_hot" &&
                    hotDiag.getString("governorLevel") == "HOT" &&
                    hotDiag.getLong("fallbackSamples") > 0L && hotDiag.getLong("fallbackMs") > 0L,
                "outcome=$hotOutcome diag=$hotDiag")
            writePcm16Wav(File(ev.dir, "fallback_hot_weather.wav"), PcmPlayback.prepare(hot.floatSamples, 16_000))
            ev.root.put("thermalHot", JSONObject()
                .put("outcome", hotOutcome)
                .put("diagnostics", hotDiag)
                .put("floatSamples", hot.floatSamples.size))

            client.setPiperStreamingTestThermal(30.0, 25.0)
            val cooled = captureReply(client, WEATHER)
            val cooledDiag = diagnostics(client)
            ev.check("thermal_recovery_returns_to_candidate",
                cooled.raw.isNotEmpty() && cooled.floats.isEmpty() &&
                    lastOutcome(cooledDiag)?.getString("status") == "COMPLETED" &&
                    cooledDiag.getString("governorLevel") == "NORMAL",
                cooledDiag.toString())

            client.setPiperStreamingTestThermal(86.0, 25.0)
            var criticalError: String? = null
            try {
                captureReply(client, WEATHER)
            } catch (error: Throwable) {
                criticalError = error.message ?: error.javaClass.simpleName
            }
            val criticalDiag = diagnostics(client)
            val criticalOutcome = lastOutcome(criticalDiag)!!
            ev.check("thermal_critical_blocks_and_surfaces_error",
                criticalError != null && criticalError.contains("thermal_critical") &&
                    criticalOutcome.getString("status") == "CANCELLED" &&
                    criticalOutcome.getString("reason") == "thermal_critical" &&
                    criticalDiag.getLong("fallbackCompleted") == 1L && criticalDiag.getLong("cancelled") == 1L,
                "error=$criticalError diag=$criticalDiag")
            ev.root.put("thermalCritical", JSONObject()
                .put("error", criticalError)
                .put("diagnostics", criticalDiag))

            client.setPiperStreamingTestThermal(30.0, 25.0)
            val criticalRecovered = captureReply(client, WEATHER)
            ev.check("thermal_critical_recovery",
                criticalRecovered.raw.isNotEmpty() && criticalRecovered.floats.isEmpty() &&
                    lastOutcome(diagnostics(client))?.getString("status") == "COMPLETED",
                diagnostics(client).toString())
            ev.write()

            // 8. Fallback failure propagation with forced HOT and injected handler failure.
            client.setPiperStreamingTestFault(PiperStreamingHost.FAULT_FALLBACK_FAIL)
            client.setPiperStreamingTestThermal(79.0, 25.0)
            var fallbackError: String? = null
            try {
                captureReply(client, WEATHER)
            } catch (error: Throwable) {
                fallbackError = error.message ?: error.javaClass.simpleName
            }
            val fallbackFailDiag = diagnostics(client)
            val fallbackFailOutcome = lastOutcome(fallbackFailDiag)!!
            ev.check("fallback_failure_propagates_to_binder_client",
                fallbackError != null && fallbackError.contains("fallback threw") &&
                    fallbackError.contains("injected production fallback failure") &&
                    fallbackFailOutcome.getString("status") == "FALLBACK_FAILED" &&
                    fallbackFailOutcome.getString("reason").contains("injected production fallback failure") &&
                    fallbackFailDiag.getLong("fallbackFailed") == 1L,
                "error=$fallbackError diag=$fallbackFailDiag")
            ev.root.put("fallbackFailure", JSONObject()
                .put("error", fallbackError)
                .put("diagnostics", fallbackFailDiag))

            // 9. Restore streaming and verify mixed-language playback plus multiple English items.
            client.setPiperStreamingTestFault(PiperStreamingHost.FAULT_NONE)
            client.setPiperStreamingTestThermal(30.0, 25.0)
            val restoredForMixed = JSONObject(client.preloadPiperStreaming())
            ev.check("streaming_restored_for_mixed", restoredForMixed.getString("state") == "READY", restoredForMixed.toString())
            val mixed = play(client, MIXED)
            val mixedDiag = diagnostics(client)
            ev.check("mixed_reply_plays_both_float_and_raw_sources",
                mixed.outcome == "finished:true" &&
                    mixed.timings.any { !it.rawPcm16 } && mixed.timings.any { it.rawPcm16 } &&
                    mixed.rawChunks.isNotEmpty() && mixed.finalUnderruns == 0,
                "outcome=${mixed.outcome} timings=${mixed.timings.map { "${it.samples}/${it.rawPcm16}" }} underruns=${mixed.finalUnderruns}")
            ev.check("mixed_candidate_utterance_completed",
                mixedDiag.getLong("completed") == 1L && mixedDiag.getLong("failed") == 0L,
                mixedDiag.toString())
            ev.root.put("playMixed", playbackJson(mixed))

            val multi = captureReply(client, "Hello. The weather is nice today.")
            val multiDiag = diagnostics(client)
            ev.check("multiple_english_utterances_use_candidate_in_order",
                multi.raw.size >= 2 && multi.floats.isEmpty() && multiDiag.getLong("completed") == 3L,
                "rawChunks=${multi.raw.size} completed=${multiDiag.getLong("completed")}")
            ev.root.put("multiEnglish", JSONObject()
                .put("rawChunks", multi.raw.size)
                .put("rawSamples", multi.raw.map { it.samples.size })
                .put("diagnostics", multiDiag))
            ev.write()

            // 10. Reference gain mode through the same real seams.
            client.configurePiperStreaming(PiperStreamingHost.MODE_REFERENCE)
            val refPreload = JSONObject(client.preloadPiperStreaming())
            ev.check("reference_preload_ready", refPreload.getString("state") == "READY", refPreload.toString())
            val reference = captureReply(client, TWO_CHUNK)
            val refDiag = diagnostics(client)
            val refOutcome = lastOutcome(refDiag)!!
            val refMetrics = metrics(refOutcome)!!
            val refPcm = reference.rawSamples
            val refRms = PiperStreamingP2Support.rmsShort(refPcm)
            ev.check("reference_two_chunks_final_pcm16",
                reference.raw.size == 2 && reference.floats.isEmpty() && reference.raw[0].samples.size == 176 * 256 &&
                    refPcm.size.toLong() == refMetrics.getLong("frames") * 256L,
                "chunks=${reference.raw.map { it.samples.size }} metrics=$refMetrics")
            ev.check("reference_waits_for_both_decodes_for_exact_gain",
                refOutcome.getString("status") == "COMPLETED" &&
                    refMetrics.getDouble("firstPcmAtMs") >= refMetrics.getDouble("decoderMs") * 0.95 &&
                    refRms in 0.125..0.142,
                "rms=$refRms firstPcmAtMs=${refMetrics.getDouble("firstPcmAtMs")} decoderMs=${refMetrics.getDouble("decoderMs")}")
            writePcm16Wav(File(ev.dir, "reference_storm_integrated.wav"), refPcm)
            ev.root.put("referenceStorm", JSONObject()
                .put("outcome", refOutcome)
                .put("rms", refRms)
                .put("peak", PiperStreamingP2Support.peakShort(refPcm))
                .put("arrivalMs", JSONArray(reference.raw.map { it.atMs })))

            val refPlay = play(client, TWO_CHUNK)
            ev.check("reference_audio_track_finished_zero_underruns",
                refPlay.outcome == "finished:true" && refPlay.timings.size == 2 &&
                    refPlay.timings.all { it.rawPcm16 } && refPlay.finalUnderruns == 0,
                "outcome=${refPlay.outcome} timings=${refPlay.timings.map { "${it.samples}/${it.underrunsAfterWrite}" }}")
            ev.root.put("playReferenceStorm", playbackJson(refPlay))
            ev.write()
            Log.i(TAG, "P2a real production seams passed")
        } finally {
            runCatching { client.setPiperStreamingTestThermal(Double.NaN, Double.NaN) }
            runCatching { client.setPiperStreamingTestFault(PiperStreamingHost.FAULT_NONE) }
            runCatching { client.configurePiperStreaming(PiperStreamingHost.MODE_OFF) }
            runCatching { ev.root.put("restoredDiagnostics", diagnostics(client)) }
            runCatching { ev.write() }
            client.close()
        }
    }

    /**
     * Cancels while the real sherpa OfflineTts fallback is synthesizing under forced HOT.
     * No candidate preload is needed for this path; the controller hands the request directly
     * to the production voice.
     */
    @Test
    fun realFallbackCancellation() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val ev = Evidence(target, "p2a-fallback-cancel")
        val client = TtsClient(target)
        try {
            waitReady(client)
            client.setPiperStreamingTestThermal(Double.NaN, Double.NaN)
            client.setPiperStreamingTestFault(PiperStreamingHost.FAULT_NONE)
            client.configurePiperStreaming(PiperStreamingHost.MODE_OFF)
            client.configurePiperStreaming(PiperStreamingHost.MODE_STREAMING)
            client.setPiperStreamingTestThermal(79.0, 25.0)
            val beforeId = lastOutcome(diagnostics(client))?.optLong("requestId") ?: 0L
            val started = android.os.SystemClock.elapsedRealtime()
            val chunks = ArrayList<FloatArray>()
            val raw = ArrayList<ShortArray>()
            var cancelledLocally = false
            var unexpected: String? = null
            try {
                client.generateMixed(
                    TWO_CHUNK,
                    1.0f,
                    { android.os.SystemClock.elapsedRealtime() - started < 150L },
                    30_000L,
                    onChunk = { chunks.add(it.copyOf()) },
                    onPcm16 = { raw.add(it.copyOf()) },
                )
            } catch (_: PlaybackCancelled) {
                cancelledLocally = true
            } catch (error: Throwable) {
                unexpected = error.message ?: error.javaClass.simpleName
            }
            val localReturnedAt = android.os.SystemClock.elapsedRealtime() - started
            val diag = waitForOutcomeAfter(client, beforeId, 20_000L)
            val outcome = lastOutcome(diag)
            ev.check("fallback_cancel_returns_to_player_promptly", cancelledLocally && unexpected == null && localReturnedAt < 2_000,
                "localReturnedMs=$localReturnedAt unexpected=$unexpected")
            ev.check("fallback_cancel_emits_no_partial_audio", chunks.isEmpty() && raw.isEmpty(),
                "floatChunks=${chunks.size} rawChunks=${raw.size}")
            ev.check("fallback_cancel_controller_outcome",
                outcome != null && outcome.getString("status") == "CANCELLED" &&
                    outcome.getString("reason") == "user_cancelled" &&
                    diag.getLong("cancelled") == 1L && diag.getLong("fallbackCompleted") == 0L &&
                    diag.getLong("fallbackFailed") == 0L,
                diag.toString())
            ev.root.put("fallbackCancel", JSONObject()
                .put("localReturnedMs", localReturnedAt)
                .put("outcome", outcome)
                .put("diagnostics", diag))
            ev.write()
            Log.i(TAG, "P2a fallback cancellation passed localReturnedMs=$localReturnedAt outcome=$outcome")
        } finally {
            runCatching { client.setPiperStreamingTestThermal(Double.NaN, Double.NaN) }
            runCatching { client.setPiperStreamingTestFault(PiperStreamingHost.FAULT_NONE) }
            runCatching { client.configurePiperStreaming(PiperStreamingHost.MODE_OFF) }
            runCatching { ev.root.put("restoredDiagnostics", diagnostics(client)) }
            runCatching { ev.write() }
            client.close()
        }
    }

    private fun playbackJson(result: PiperStreamingP2Support.PlaybackResult): JSONObject {
        val timings = JSONArray()
        for (timing in result.timings) timings.put(timingJson(timing, result.startedAtMs))
        return JSONObject()
            .put("outcome", result.outcome)
            .put("firstAudioAtMs", result.firstAudioAtMs)
            .put("stopRequestedAtMs", result.stopRequestedAtMs)
            .put("finishedAtMs", result.finishedAtMs)
            .put("rawChunks", result.rawChunks.size)
            .put("rawSamples", result.rawSamples.size)
            .put("rms", if (result.rawSamples.isNotEmpty()) PiperStreamingP2Support.rmsShort(result.rawSamples) else 0.0)
            .put("finalUnderruns", result.finalUnderruns)
            .put("timings", timings)
    }

    private fun waitForOutcomeAfter(client: TtsClient, previousRequestId: Long, timeoutMs: Long): JSONObject {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        var latest = diagnostics(client)
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val outcome = lastOutcome(latest)
            if (outcome != null && outcome.optLong("requestId") > previousRequestId) return latest
            Thread.sleep(50)
            latest = diagnostics(client)
        }
        return latest
    }

    companion object {
        private const val TAG = "F300P2"
    }
}
