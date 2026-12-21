package com.f300.aiptt

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.f300.aiptt.PiperStreamingP2Support.Evidence
import com.f300.aiptt.PiperStreamingP2Support.diagnostics
import com.f300.aiptt.PiperStreamingP2Support.lastOutcome
import com.f300.aiptt.PiperStreamingP2Support.metrics
import com.f300.aiptt.PiperStreamingP2Support.play
import com.f300.aiptt.PiperStreamingP2Support.waitReady
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P3 real-sensor thermal probe. It does not inject temperatures: the host may apply a real
 * CPU stress load while this test repeatedly drives the production candidate/AudioTrack path.
 * The probe records the real filtered admission reading, raw sensor value, governor level and
 * resulting outcome so the calibrated WARM/HOT/CRITICAL transitions can be audited.
 */
@RunWith(AndroidJUnit4::class)
class PiperStreamingP3ThermalInstrumentedTest {
    @Test
    fun realSensorStressProbe() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val tag = args.getString("tag") ?: "p3-thermal-stress"
        val iterations = (args.getString("iterations") ?: "30").toInt().coerceIn(1, 300)
        val target = instrumentation.targetContext
        val ev = Evidence(target, tag)
        val client = TtsClient(target)
        val entries = JSONArray()
        val seen = linkedSetOf<String>()
        var fallbackThermalHot = 0
        var fallbackThermalCritical = 0
        var abortedCandidateThermalCritical = 0
        var cancelledThermalCritical = 0
        try {
            waitReady(client)
            client.setPiperStreamingTestThermal(Double.NaN, Double.NaN)
            client.setPiperStreamingTestFault(PiperStreamingHost.FAULT_NONE)
            client.configurePiperStreaming(PiperStreamingHost.MODE_OFF)
            client.configurePiperStreaming(PiperStreamingHost.MODE_STREAMING)
            val preload = JSONObject(client.preloadPiperStreaming())
            ev.root.put("suite", "p3-thermal-stress")
            ev.root.put("preload", preload)
            ev.root.put("iterationsPlanned", iterations)
            ev.root.put("deviceModel", android.os.Build.MODEL)
            ev.root.put("startDiagnostics", diagnostics(client))
            ev.check("stress_probe_preload_ready", preload.getString("state") == "READY", preload.toString())
            ev.write()
            val started = SystemClock.elapsedRealtime()
            for (index in 0 until iterations) {
                val before = diagnostics(client)
                val playbackStarted = SystemClock.elapsedRealtime()
                val result = play(client, PiperStreamingP2Support.WEATHER, startTimeoutMs = 90_000L, finishTimeoutMs = 90_000L)
                val after = diagnostics(client)
                val outcome = lastOutcome(after)
                val m = outcome?.let { metrics(it) }
                val level = after.optString("governorLevel")
                seen.add(level)
                val outcomeStatus = outcome?.optString("status")
                val outcomeReason = outcome?.optString("reason")
                if (outcomeStatus == "FALLBACK_COMPLETED" && outcomeReason == "thermal_hot") fallbackThermalHot++
                if (outcomeStatus == "FALLBACK_COMPLETED" && outcomeReason == "thermal_critical") fallbackThermalCritical++
                if (outcomeStatus == "FALLBACK_COMPLETED" && outcomeReason == "thermal_critical" && m != null) abortedCandidateThermalCritical++
                if (outcomeStatus == "CANCELLED" && outcomeReason == "thermal_critical") cancelledThermalCritical++
                val row = JSONObject()
                    .put("seq", index)
                    .put("atMs", playbackStarted - started)
                    .put("outcome", result.outcome)
                    .put("firstAudioAtMs", result.firstAudioAtMs)
                    .put("finishedAtMs", result.finishedAtMs)
                    .put("underruns", result.finalUnderruns)
                    .put("rawChunks", result.rawChunks.size)
                    .put("rawSamples", result.rawSamples.size)
                    .put("levelBefore", before.optString("governorLevel"))
                    .put("cpuBefore", before.optDouble("cpuC", Double.NaN))
                    .put("levelAfter", level)
                    .put("cpuFilteredAfter", after.optDouble("cpuC", Double.NaN))
                    .put("cpuRawAfter", after.optDouble("cpuRawC", Double.NaN))
                    .put("gpuRawAfter", after.optDouble("gpuRawC", Double.NaN))
                    .put("batteryAfter", after.optDouble("batteryC", Double.NaN))
                    .put("coolingState", after.optInt("coolingState", -1))
                    .put("thermalSamples", after.optLong("thermalSamples", 0L))
                    .put("lastOutcome", outcome)
                    .put("metrics", m)
                    .put("transitions", after.optJSONArray("governorTransitions") ?: JSONArray())
                entries.put(row)
                ev.root.put("entries", entries)
                ev.root.put("elapsedWallMs", SystemClock.elapsedRealtime() - started)
                ev.write()
            }
            ev.root.put("finalDiagnostics", diagnostics(client))
            ev.root.put("levelsObserved", JSONArray(seen.toList()))
            ev.root.put("fallbackThermalHotCount", fallbackThermalHot)
            ev.root.put("fallbackThermalCriticalCount", fallbackThermalCritical)
            ev.root.put("abortedCandidateThermalCriticalCount", abortedCandidateThermalCritical)
            ev.root.put("cancelledThermalCriticalCount", cancelledThermalCritical)
            ev.check("stress_probe_completed", entries.length() == iterations, "entries=${entries.length()}")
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
}
