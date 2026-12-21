package com.f300.aiptt

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import android.util.Log
import com.f300.aiptt.piperstream.PiperStreamingController
import com.f300.aiptt.piperstream.PiperStreamingNative
import com.f300.aiptt.piperstream.SynthMetrics
import com.f300.aiptt.piperstream.ThermalGovernor
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.function.BooleanSupplier

/**
 * Production host for the P1 Piper split-decoder candidate.
 *
 * <p>The service keeps this host disabled unless {@link #MODE_STREAMING} or
 * {@link #MODE_REFERENCE} is explicitly selected through the local Binder. In particular,
 * creating the host does not load the candidate native library or models. The fallback path
 * always drives the existing sherpa FP32 Piper voice in this process.
 */
class PiperStreamingHost(
    context: Context,
    private val fallbackTts: () -> OfflineTts,
) : AutoCloseable {
    private val app = context.applicationContext
    private val lock = Any()
    private val preloadLock = Any()
    private val lastLock = Any()
    private val requestSequence = AtomicLong(1_000L)
    private val requests = ConcurrentHashMap<Long, Request>()

    @Volatile private var mode = MODE_OFF
    @Volatile private var fault = FAULT_NONE
    @Volatile private var controller: PiperStreamingController? = null
    @Volatile private var state = "OFF"
    @Volatile private var forcedReading: ThermalGovernor.Reading? = null
    @Volatile private var lastReading = ThermalGovernor.Reading.invalid()
    private val thermalLock = Any()
    @Volatile private var thermalSampling = false
    private var thermalThread: Thread? = null
    private var filteredCpuC = Double.NaN
    private var lastRawCpuC = Double.NaN
    private var lastRawGpuC = Double.NaN
    private var lastRawBatteryC = Double.NaN
    private var lastCoolingState = -1
    private var thermalSamples = 0L
    private var rawCpuMinC = Double.POSITIVE_INFINITY
    private var rawCpuMaxC = Double.NEGATIVE_INFINITY
    private var filteredCpuMinC = Double.POSITIVE_INFINITY
    private var filteredCpuMaxC = Double.NEGATIVE_INFINITY
    private var rawGpuMaxC = Double.NEGATIVE_INFINITY
    private val thermalTrace = ArrayDeque<DoubleArray>()
    @Volatile private var installedPaths: Pair<String, String>? = null
    @Volatile private var installError: String? = null
    @Volatile private var lastPreloadMs = -1L
    @Volatile private var warmupValues: DoubleArray? = null
    @Volatile private var lastOutcome: PiperStreamingController.Outcome? = null
    @Volatile private var lastFallbackMs = -1L
    @Volatile private var lastFallbackSamples = 0L

    private val completed = AtomicLong()
    private val fallbackCompleted = AtomicLong()
    private val cancelled = AtomicLong()
    private val failed = AtomicLong()
    private val fallbackFailed = AtomicLong()
    private val outcomeHistory = ArrayDeque<JSONObject>()

    private val governor = ThermalGovernor()

    private val thermalSource = PiperStreamingController.ThermalSource {
        val forced = forcedReading
        if (forced != null) {
            lastReading = forced
            forced
        } else {
            val reading = lastReading
            if (reading.valid) reading else sampleRealThermal()
        }
    }

    private data class Request(
        val token: Int,
        val tokens: Array<String>,
        val onPcm16: (ShortArray) -> Unit,
        val onFallback: (FloatArray) -> Unit,
        val future: CompletableFuture<PiperStreamingController.Outcome>,
    )

    class Submission internal constructor(
        val requestId: Long,
        val future: CompletableFuture<PiperStreamingController.Outcome>,
    )

    private val listener = object : PiperStreamingController.Listener {
        override fun onPcm(
            requestId: Long,
            pcm: ShortArray,
            chunkIndex: Int,
            chunkCount: Int,
            startFrame: Int,
            endFrame: Int,
            contextFrames: Int,
            last: Boolean,
        ) {
            // Runs on the controller worker. Exceptions are captured by the controller as a
            // listener failure and surfaced to the waiting service worker.
            requests[requestId]?.onPcm16?.invoke(pcm)
        }

        override fun onOutcome(outcome: PiperStreamingController.Outcome) {
            when (outcome.status) {
                PiperStreamingController.Outcome.Status.COMPLETED -> completed.incrementAndGet()
                PiperStreamingController.Outcome.Status.FALLBACK_COMPLETED -> fallbackCompleted.incrementAndGet()
                PiperStreamingController.Outcome.Status.CANCELLED -> cancelled.incrementAndGet()
                PiperStreamingController.Outcome.Status.FAILED -> failed.incrementAndGet()
                PiperStreamingController.Outcome.Status.FALLBACK_FAILED -> {
                    failed.incrementAndGet()
                    fallbackFailed.incrementAndGet()
                }
            }
            synchronized(lastLock) {
                lastOutcome = outcome
                outcomeHistory.addLast(outcomeJson(outcome))
                while (outcomeHistory.size > HISTORY_LIMIT) outcomeHistory.removeFirst()
            }
            val request = requests.remove(outcome.requestId)
            request?.future?.complete(outcome)
            Log.i(
                TAG,
                "OUTCOME id=${outcome.requestId} status=${outcome.status} reason=${outcome.reason} " +
                    "elapsedMs=${outcome.elapsedMs} chunks=${outcome.metrics?.chunksDelivered ?: 0}",
            )
        }
    }

    private val fallback = object : PiperStreamingController.FallbackHandler {
        override fun generate(
            requestId: Long,
            phonemeIds: IntArray,
            speed: Float,
            reason: String,
            candidateMetrics: SynthMetrics?,
            isCancelled: BooleanSupplier,
        ): Boolean {
            val request = requests[requestId] ?: throw IOException("fallback request disappeared")
            if (fault == FAULT_FALLBACK_FAIL) throw IOException("injected production fallback failure")
            val started = SystemClock.elapsedRealtime()
            val pieces = ArrayList<FloatArray>()
            val tts = fallbackTts()
            // Existing sherpa Piper FP32 voice. The callback form keeps the same whole-utterance
            // output while allowing an active cancel to stop between native generation batches.
            val audio = tts.generateWithConfigAndCallback(
                "",
                GenerationConfig(sid = 0, speed = speed, tokens = arrayOf(request.tokens)),
            ) { samples ->
                if (isCancelled.asBoolean) {
                    0
                } else {
                    pieces.add(samples.copyOf())
                    1
                }
            }
            if (isCancelled.asBoolean) return false
            val raw = when {
                pieces.isNotEmpty() -> {
                    val total = pieces.sumOf { it.size }
                    val joined = FloatArray(total)
                    var offset = 0
                    for (piece in pieces) {
                        piece.copyInto(joined, offset)
                        offset += piece.size
                    }
                    joined
                }
                audio.samples.isNotEmpty() -> audio.samples.copyOf()
                else -> FloatArray(0)
            }
            if (raw.isEmpty()) throw IOException("production OfflineTts returned no fallback audio")
            // Production English receives level matching here; SpeechPlayer then performs the
            // existing soft limiter/fade/PCM16 conversion for float fallback chunks.
            val leveled = PcmPlayback.matchSpeechLevel(raw)
            if (isCancelled.asBoolean) return false
            request.onFallback(leveled)
            synchronized(lastLock) {
                lastFallbackMs = SystemClock.elapsedRealtime() - started
                lastFallbackSamples = raw.size.toLong()
            }
            Log.i(
                TAG,
                "FALLBACK id=$requestId reason=$reason voice=sherpa-offline-tts-piper-fp32 " +
                    "samples=${raw.size} ms=${SystemClock.elapsedRealtime() - started}",
            )
            return true
        }
    }

    /** Selects the candidate mode. Default is MODE_OFF; changing mode recreates the controller. */
    fun configure(newMode: Int, newFault: Int = fault) {
        require(newMode == MODE_OFF || newMode == MODE_STREAMING || newMode == MODE_REFERENCE) {
            "unknown Piper streaming mode: $newMode"
        }
        val sanitizedFault = if (BuildConfig.DEBUG) newFault else FAULT_NONE
        val old: PiperStreamingController?
        synchronized(lock) {
            if (newMode == mode && sanitizedFault == fault && (newMode == MODE_OFF || controller != null)) return
            old = controller
            controller = null
            mode = newMode
            fault = sanitizedFault
            resetDiagnosticsLocked()
            if (newMode != MODE_OFF) {
                val paths = resolveModelPathsLocked()
                controller = PiperStreamingController(
                    paths.first,
                    paths.second,
                    null,
                    thermalSource,
                    governor,
                    QUEUE_CAPACITY,
                    listener,
                    fallback,
                )
                state = "IDLE"
            } else {
                state = "OFF"
            }
            restartThermalSampler(newMode != MODE_OFF)
        }
        old?.close()
    }

    /** Debug-build-only fault injection used by instrumentation tests. */
    fun setTestFault(value: Int) {
        if (!BuildConfig.DEBUG) return
        require(value in FAULT_NONE..FAULT_NATIVE_RUNTIME_FAIL) { "unknown test fault $value" }
        if (value == fault) return
        val currentMode = mode
        if (currentMode == MODE_OFF) {
            fault = value
        } else {
            configure(currentMode, value)
        }
    }

    /** Debug-build-only thermal override. Pass NaN or negative values to return to real sensors. */
    fun setTestThermalOverride(cpuC: Double, batteryC: Double) {
        if (!BuildConfig.DEBUG) return
        forcedReading = if (cpuC.isFinite() && batteryC.isFinite() && cpuC >= 0.0 && batteryC >= 0.0) {
            ThermalGovernor.Reading.valid(cpuC, batteryC)
        } else {
            null
        }
        forcedReading?.let { lastReading = it }
        if (forcedReading == null && mode != MODE_OFF) sampleRealThermal()
    }

    fun isEnabled(): Boolean = mode != MODE_OFF

    fun selectedMode(): Int = mode

    /** Loads both candidate ORT sessions and runs the validated warmup, returning diagnostics JSON. */
    fun preload(): String {
        val current = synchronized(lock) { controller } ?: return diagnosticsJson()
        synchronized(preloadLock) {
            val started = SystemClock.elapsedRealtime()
            state = "LOADING"
            try {
                val warm = current.preload()
                val failure = current.initializationFailure
                if (failure != null || warm == null || warm.size < 9) {
                    state = "FAILED"
                    installError = failure?.message ?: "warmup returned incomplete metrics"
                    warmupValues = null
                } else {
                    warmupValues = warm.copyOf()
                    state = "READY"
                }
            } catch (error: Throwable) {
                state = "FAILED"
                installError = error.message ?: error.javaClass.simpleName
                warmupValues = null
            }
            lastPreloadMs = SystemClock.elapsedRealtime() - started
            Log.i(TAG, "PRELOAD state=$state ms=$lastPreloadMs")
        }
        return diagnosticsJson()
    }

    /** Enqueues a candidate utterance. Returns null when the bounded queue is full. */
    @Throws(Exception::class)
    fun submit(
        token: Int,
        tokens: Array<String>,
        ids: IntArray,
        speed: Float,
        modeValue: Int,
        onPcm16: (ShortArray) -> Unit,
        onFallback: (FloatArray) -> Unit,
    ): Submission? {
        val current = controller ?: throw IllegalStateException("Piper streaming candidate is disabled")
        val nativeMode = when (modeValue) {
            MODE_STREAMING -> PiperStreamingNative.MODE_STREAMING
            MODE_REFERENCE -> PiperStreamingNative.MODE_REFERENCE
            else -> throw IllegalArgumentException("unknown Piper streaming mode $modeValue")
        }
        val requestId = requestSequence.incrementAndGet()
        val future = CompletableFuture<PiperStreamingController.Outcome>()
        requests[requestId] = Request(token, tokens.copyOf(), onPcm16, onFallback, future)
        val submittedIds = if (fault == FAULT_NATIVE_RUNTIME_FAIL) intArrayOf(-1, 0, 2) else ids
        val accepted = try {
            current.submit(requestId, submittedIds, speed, nativeMode)
        } catch (error: Throwable) {
            requests.remove(requestId)
            throw error
        }
        if (!accepted) {
            requests.remove(requestId)
            return null
        }
        return Submission(requestId, future)
    }

    fun cancel(requestId: Long): Boolean = controller?.cancel(requestId) ?: false

    fun modeName(): String = when (mode) {
        MODE_OFF -> "off"
        MODE_STREAMING -> "streaming"
        MODE_REFERENCE -> "reference"
        else -> "unknown"
    }

    fun diagnosticsJson(): String = synchronized(lastLock) {
        val root = JSONObject()
        root.put("schema", "f300.piper-streaming-host/1")
        root.put("mode", mode)
        root.put("modeName", modeName())
        root.put("fault", fault)
        root.put("state", state)
        root.put("preloadMs", lastPreloadMs)
        root.put("modelInstallError", installError ?: JSONObject.NULL)
        root.put("completed", completed.get())
        root.put("fallbackCompleted", fallbackCompleted.get())
        root.put("cancelled", cancelled.get())
        root.put("failed", failed.get())
        root.put("fallbackFailed", fallbackFailed.get())
        root.put("fallbackMs", lastFallbackMs)
        root.put("fallbackSamples", lastFallbackSamples)
        root.put("fallbackVoice", "sherpa-offline-tts-piper-fp32")
        val warm = warmupValues
        if (warm != null && warm.size >= 9) {
            root.put(
                "warmup",
                JSONObject()
                    .put("totalMs", warm[0])
                    .put("encoderMs", warm[1])
                    .put("decoderMs", warm[2])
                    .put("frames", warm[3])
                    .put("channels", warm[4])
                    .put("decoderSamples", warm[5])
                    .put("outputMin", warm[6])
                    .put("latentMin", warm[7])
                    .put("latentMax", warm[8]),
            )
        }
        root.put("governorLevel", governor.current().name)
        val transitions = JSONArray()
        for (transition in governor.transitions()) {
            transitions.put(
                JSONObject()
                    .put("atMs", transition.atMs)
                    .put("from", transition.from.name)
                    .put("to", transition.to.name)
                    .put("cpuC", transition.cpuC)
                    .put("batteryC", transition.batteryC),
            )
        }
        root.put("governorTransitions", transitions)
        val reading = lastReading
        if (reading.valid) {
            root.put("cpuC", reading.cpuC)
            root.put("batteryC", reading.batteryC)
            root.put("thermalOverridden", forcedReading != null)
        }
        synchronized(thermalLock) {
            root.put("thermalSampling", thermalSampling)
            root.put("thermalSamples", thermalSamples)
            root.put("thermalSampleIntervalMs", THERMAL_SAMPLE_INTERVAL_MS)
            root.put("cpuFilteredC", filteredCpuC.takeIf { it.isFinite() } ?: JSONObject.NULL)
            root.put("cpuRawC", lastRawCpuC.takeIf { it.isFinite() } ?: JSONObject.NULL)
            root.put("gpuRawC", lastRawGpuC.takeIf { it.isFinite() } ?: JSONObject.NULL)
            root.put("rawBatteryC", lastRawBatteryC.takeIf { it.isFinite() } ?: JSONObject.NULL)
            root.put("coolingState", lastCoolingState)
            if (thermalSamples > 0) {
                root.put("cpuRawMinC", rawCpuMinC)
                root.put("cpuRawMaxC", rawCpuMaxC)
                root.put("cpuFilteredMinC", filteredCpuMinC)
                root.put("cpuFilteredMaxC", filteredCpuMaxC)
                if (rawGpuMaxC.isFinite()) root.put("gpuRawMaxC", rawGpuMaxC)
            }
            if (BuildConfig.DEBUG && thermalTrace.isNotEmpty()) {
                val trace = JSONArray()
                for (sample in thermalTrace) {
                    val row = JSONArray()
                    for (value in sample) {
                        if (value.isFinite()) row.put(value) else row.put(JSONObject.NULL)
                    }
                    trace.put(row)
                }
                root.put("thermalTraceColumns", JSONArray().put("atMs").put("rawCpuC").put("rawGpuC")
                    .put("rawBatteryC").put("filteredCpuC").put("coolingState"))
                root.put("thermalTrace", trace)
            }
        }
        val current = controller
        root.put("controllerAttached", current != null)
        if (current != null) {
            root.put("activeRequestId", current.activeRequestId())
            root.put("pendingCount", current.pendingCount())
        }
        val outcome = lastOutcome
        if (outcome != null) {
            root.put("lastOutcome", outcomeJson(outcome))
        }
        root.put("outcomeHistory", JSONArray().also { array -> for (item in outcomeHistory) array.put(item) })
        root.toString()
    }

    override fun close() {
        val old: PiperStreamingController?
        synchronized(lock) {
            old = controller
            controller = null
            state = "CLOSED"
            mode = MODE_OFF
            restartThermalSampler(false)
        }
        old?.close()
    }

    private fun resetDiagnosticsLocked() {
        installError = null
        lastPreloadMs = -1L
        warmupValues = null
        lastOutcome = null
        lastFallbackMs = -1L
        lastFallbackSamples = 0L
        completed.set(0)
        fallbackCompleted.set(0)
        cancelled.set(0)
        failed.set(0)
        fallbackFailed.set(0)
        outcomeHistory.clear()
        governor.observe(ThermalGovernor.Reading.valid(0.0, 0.0))
        governor.clearTransitions()
    }

    /**
     * Keeps a low-rate real-sensor trace while the opt-in candidate is configured. The sensor
     * behind cpu-thmzone is quantized and jumps by several degrees between adjacent samples, so
     * governor admission uses an asymmetric EWMA while raw samples remain available for audit.
     */
    private fun restartThermalSampler(enabled: Boolean) {
        val previous: Thread?
        synchronized(thermalLock) {
            thermalSampling = false
            previous = thermalThread
            thermalThread = null
        }
        previous?.interrupt()
        if (previous != null && previous !== Thread.currentThread()) {
            try {
                previous.join(1_000L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        synchronized(thermalLock) {
            filteredCpuC = Double.NaN
            lastRawCpuC = Double.NaN
            lastRawGpuC = Double.NaN
            lastRawBatteryC = Double.NaN
            lastCoolingState = -1
            thermalSamples = 0L
            rawCpuMinC = Double.POSITIVE_INFINITY
            rawCpuMaxC = Double.NEGATIVE_INFINITY
            filteredCpuMinC = Double.POSITIVE_INFINITY
            filteredCpuMaxC = Double.NEGATIVE_INFINITY
            rawGpuMaxC = Double.NEGATIVE_INFINITY
            thermalTrace.clear()
            if (forcedReading == null) lastReading = ThermalGovernor.Reading.invalid()
            if (enabled) {
                thermalSampling = true
                val thread = Thread({ thermalSamplingLoop() }, "f300-piper-thermal-sampler")
                thread.isDaemon = true
                thermalThread = thread
                thread.start()
            }
        }
    }

    private fun thermalSamplingLoop() {
        while (true) {
            synchronized(thermalLock) {
                if (!thermalSampling) return
            }
            if (forcedReading == null) sampleRealThermal()
            try {
                Thread.sleep(THERMAL_SAMPLE_INTERVAL_MS)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private data class RawThermal(
        val cpuC: Double,
        val gpuC: Double,
        val batteryC: Double,
        val coolingState: Int,
    ) {
        val valid: Boolean get() = cpuC.isFinite() && batteryC.isFinite()
    }

    private fun sampleRealThermal(): ThermalGovernor.Reading {
        val raw = readRawThermal()
        synchronized(thermalLock) {
            if (forcedReading != null) return lastReading
            if (!raw.valid) return lastReading
            filteredCpuC = when {
                !filteredCpuC.isFinite() -> raw.cpuC
                raw.cpuC > filteredCpuC -> filteredCpuC + CPU_FILTER_ATTACK * (raw.cpuC - filteredCpuC)
                else -> filteredCpuC + CPU_FILTER_DECAY * (raw.cpuC - filteredCpuC)
            }
            lastRawCpuC = raw.cpuC
            lastRawGpuC = raw.gpuC
            lastRawBatteryC = raw.batteryC
            lastCoolingState = raw.coolingState
            val reading = ThermalGovernor.Reading.valid(filteredCpuC, raw.batteryC)
            lastReading = reading
            thermalSamples++
            rawCpuMinC = minOf(rawCpuMinC, raw.cpuC)
            rawCpuMaxC = maxOf(rawCpuMaxC, raw.cpuC)
            filteredCpuMinC = minOf(filteredCpuMinC, filteredCpuC)
            filteredCpuMaxC = maxOf(filteredCpuMaxC, filteredCpuC)
            if (raw.gpuC.isFinite()) rawGpuMaxC = maxOf(rawGpuMaxC, raw.gpuC)
            if (thermalTrace.size >= THERMAL_TRACE_LIMIT) thermalTrace.removeFirst()
            thermalTrace.addLast(
                doubleArrayOf(
                    SystemClock.elapsedRealtime().toDouble(),
                    raw.cpuC,
                    raw.gpuC,
                    raw.batteryC,
                    filteredCpuC,
                    raw.coolingState.toDouble(),
                ),
            )
            return reading
        }
    }

    private fun resolveModelPathsLocked(): Pair<String, String> {
        if (fault == FAULT_NATIVE_INIT_FAIL) {
            val missing = File(app.filesDir, "piper-streaming-a12-injected-missing")
            return Pair(File(missing, "encoder.onnx").absolutePath, File(missing, "decoder.onnx").absolutePath)
        }
        installedPaths?.let { cached ->
            if (File(cached.first).isFile && File(cached.second).isFile) return cached
        }
        return try {
            val dir = File(app.filesDir, "piper-streaming-a12")
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("unable to create candidate model directory")
            val encoder = File(dir, "encoder.onnx")
            val decoder = File(dir, "decoder.onnx")
            installModel(ASSET_ENCODER, encoder, SHA256_ENCODER)
            installModel(ASSET_DECODER, decoder, SHA256_DECODER)
            Pair(encoder.absolutePath, decoder.absolutePath).also { installedPaths = it }
        } catch (error: Throwable) {
            installError = "candidate model install failed: ${error.message ?: error.javaClass.simpleName}"
            Log.e(TAG, installError, error)
            val missing = File(app.filesDir, "piper-streaming-a12-unavailable")
            Pair(File(missing, "encoder.onnx").absolutePath, File(missing, "decoder.onnx").absolutePath)
        }
    }

    private fun installModel(assetPath: String, target: File, expectedSha256: String) {
        if (target.isFile && sha256(target) == expectedSha256) return
        val temporary = File(target.parentFile, target.name + ".part")
        if (temporary.exists()) temporary.delete()
        app.assets.open(assetPath).use { input ->
            FileOutputStream(temporary).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.fd.sync()
            }
        }
        val actual = sha256(temporary)
        if (actual != expectedSha256) {
            temporary.delete()
            throw IOException("candidate asset hash mismatch for $assetPath: $actual")
        }
        if (target.exists() && !target.delete()) {
            temporary.delete()
            throw IOException("unable to replace candidate model $target")
        }
        if (!temporary.renameTo(target)) {
            temporary.delete()
            throw IOException("unable to install candidate model $target")
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { String.format(Locale.US, "%02X", it) }
    }

    private fun readRawThermal(): RawThermal {
        var cpu = Double.NaN
        var gpu = Double.NaN
        val zones = File("/sys/class/thermal").listFiles()
        if (zones != null) {
            for (zone in zones) {
                if (!zone.name.startsWith("thermal_zone")) continue
                val type = firstLine(File(zone, "type"))?.lowercase(Locale.US) ?: continue
                val raw = firstLine(File(zone, "temp")) ?: continue
                val value = try {
                    raw.trim().toDouble().let { if (it > 1000.0) it / 1000.0 else it }
                } catch (_: NumberFormatException) {
                    Double.NaN
                }
                if (!value.isFinite()) continue
                if (type.contains("cpu") && (!cpu.isFinite() || value > cpu)) cpu = value
                if (type.contains("gpu") && (!gpu.isFinite() || value > gpu)) gpu = value
            }
        }
        val battery = readBatteryC()
        val cooling = firstLine(File("/sys/class/thermal/cooling_device0/cur_state"))?.trim()?.toIntOrNull() ?: -1
        return RawThermal(cpu, gpu, battery, cooling)
    }

    private fun readBatteryC(): Double {
        val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return Double.NaN
        val tenths = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        if (tenths == Int.MIN_VALUE) return Double.NaN
        return tenths / 10.0
    }

    private fun firstLine(file: File): String? = try {
        file.bufferedReader().use { it.readLine() }
    } catch (_: Throwable) {
        null
    }

    private fun metricsJson(metrics: SynthMetrics): JSONObject = JSONObject()
        .put("status", metrics.status)
        .put("encoderMs", metrics.encoderMs)
        .put("decoderMs", metrics.decoderMs)
        .put("totalMs", metrics.totalMs)
        .put("frames", metrics.frames)
        .put("channels", metrics.channels)
        .put("chunksDecoded", metrics.chunksDecoded)
        .put("chunksDelivered", metrics.chunksDelivered)
        .put("firstChunkDecodeMs", metrics.firstChunkDecodeMs)
        .put("firstPcmAtMs", metrics.firstPcmAtMs)
        .put("audioSamples", metrics.audioSamples)
        .put("gain", metrics.gain)
        .put("latentMin", metrics.latentMin)
        .put("latentMax", metrics.latentMax)
        .put("effectiveMode", metrics.effectiveMode)

    private fun outcomeJson(outcome: PiperStreamingController.Outcome): JSONObject {
        val out = JSONObject()
            .put("requestId", outcome.requestId)
            .put("status", outcome.status.name)
            .put("reason", outcome.reason)
            .put("elapsedMs", outcome.elapsedMs)
        outcome.metrics?.let { out.put("metrics", metricsJson(it)) }
        return out
    }

    companion object {
        private const val TAG = "F300PiperHost"
        const val MODE_OFF = 0
        const val MODE_STREAMING = 1
        const val MODE_REFERENCE = 2

        const val FAULT_NONE = 0
        const val FAULT_NATIVE_INIT_FAIL = 1
        const val FAULT_FALLBACK_FAIL = 2
        const val FAULT_NATIVE_RUNTIME_FAIL = 3

        private const val QUEUE_CAPACITY = 4
        private const val HISTORY_LIMIT = 128
        private const val THERMAL_TRACE_LIMIT = 8192
        private const val THERMAL_SAMPLE_INTERVAL_MS = 250L
        private const val CPU_FILTER_ATTACK = 0.25
        private const val CPU_FILTER_DECAY = 0.08
        private const val ASSET_ENCODER = "models/tts-piper-streaming-a12/encoder.onnx"
        private const val ASSET_DECODER = "models/tts-piper-streaming-a12/decoder.onnx"
        private const val SHA256_ENCODER = "FA229C0EBE0E98BB396F88A2F8DA32C025F2C055E5F84F40AE3BD5ACE7E14D7F"
        private const val SHA256_DECODER = "66CC1147F1C4823E807805F41723492DA97BE3F2EDE0A893527DA8895917479E"
    }
}
