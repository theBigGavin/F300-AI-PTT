package com.f300.aiptt

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Starts the two dedicated engine processes. Both are independent of the UI process lifetime. */
internal object EngineLauncher {
    fun startAsr(context: Context) = start(context, AsrEngineService::class.java)
    fun startTts(context: Context) = start(context, TtsEngineService::class.java)

    fun startAll(context: Context) {
        startAsr(context)
        startTts(context)
    }

    private fun start(context: Context, service: Class<*>) {
        try {
            val intent = Intent(context, service)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent) else context.startService(intent)
        } catch (error: Throwable) {
            Log.e("F300Engines", "Unable to start ${service.simpleName}", error)
        }
    }
}

internal class AsrClient(context: Context) : ServiceConnection {
    private val app = context.applicationContext
    @Volatile private var service: IAsrService? = null
    @Volatile private var bound = false

    init {
        EngineLauncher.startAsr(app)
        try {
            bound = app.bindService(Intent(app, AsrEngineService::class.java), this, Context.BIND_AUTO_CREATE)
        } catch (error: Throwable) {
            Log.e("F300Engines", "Unable to bind ASR service", error)
        }
    }

    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
        service = IAsrService.Stub.asInterface(binder)
        Log.i("F300Engines", "ASR service connected")
    }

    override fun onServiceDisconnected(name: ComponentName?) {
        service = null
        Log.w("F300Engines", "ASR service disconnected")
    }

    fun isReady(): Boolean = status() == "ready"
    fun status(): String = try { service?.status ?: "ASR 服务连接中" } catch (_: RemoteException) { "ASR 服务重连中" }
    fun reset() { await()?.reset() }
    fun append(samples: ShortArray) {
        val bytes = ByteArray(samples.size * 2)
        for (index in samples.indices) {
            val value = samples[index].toInt()
            bytes[index * 2] = (value and 0xff).toByte()
            bytes[index * 2 + 1] = ((value shr 8) and 0xff).toByte()
        }
        await()?.append(bytes)
    }
    fun decode(finalFlag: Boolean): String = await()?.decode(finalFlag) ?: ""
    fun isConnected(): Boolean = service != null

    private fun await(timeoutMs: Long = 30_000): IAsrService? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            service?.let { return it }
            Thread.sleep(20)
        }
        return null
    }

    fun close() {
        service = null
        if (bound) {
            bound = false
            try { app.unbindService(this) } catch (_: Throwable) {}
        }
    }
}

/** Binder client for the TTS process. Chunk callbacks preserve SentencePlayer backpressure/cancel. */
class TtsClient(context: Context) : ServiceConnection {
    private val app = context.applicationContext
    @Volatile private var service: ITtsService? = null
    @Volatile private var bound = false
    // Request ids must be unique across every TtsClient in the process. A per-client counter
    // starting at 1 let a fresh Activity/Settings client collide with a cancelled or active
    // request id owned by another client, which the service could not tell apart.
    private val nextToken: AtomicInteger get() = TOKEN_SEQUENCE
    private val callbacks = ConcurrentHashMap<Int, ITtsCallback.Stub>()

    init {
        EngineLauncher.startTts(app)
        try {
            bound = app.bindService(Intent(app, TtsEngineService::class.java), this, Context.BIND_AUTO_CREATE)
        } catch (error: Throwable) {
            Log.e("F300Engines", "Unable to bind TTS service", error)
        }
    }

    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
        service = ITtsService.Stub.asInterface(binder)
        Log.i("F300Engines", "TTS service connected")
    }

    override fun onServiceDisconnected(name: ComponentName?) {
        service = null
        Log.w("F300Engines", "TTS service disconnected")
    }

    fun isReady(): Boolean = status() == "ready"
    fun status(): String = try { service?.status ?: "TTS 服务连接中" } catch (_: RemoteException) { "TTS 服务重连中" }
    fun isConnected(): Boolean = service != null

    fun sampleRate(): Int = await()?.sampleRate ?: 16_000
    fun configureForBenchmark(maxCallbackSamples: Int, maxChars: Int) {
        await()?.configureForBenchmark(maxCallbackSamples, maxChars)
    }

    /** Selects the default-off Piper split-decoder candidate in the :tts process. */
    fun configurePiperStreaming(mode: Int) {
        (await() ?: throw IOException("离线播报服务未连接")).configurePiperStreaming(mode)
    }

    /** Loads the candidate sessions/warmup and returns the resulting host diagnostics JSON. */
    fun preloadPiperStreaming(): String =
        (await() ?: throw IOException("离线播报服务未连接")).preloadPiperStreaming()

    fun piperStreamingDiagnostics(): String = try {
        service?.piperStreamingDiagnostics ?: "{}"
    } catch (_: RemoteException) {
        "{}"
    }

    /** Debug-build-only instrumentation hooks; ignored by release services. */
    fun setPiperStreamingTestFault(fault: Int) {
        await()?.setPiperStreamingTestFault(fault)
    }

    fun setPiperStreamingTestThermal(cpuC: Double, batteryC: Double) {
        await()?.setPiperStreamingTestThermal(cpuC, batteryC)
    }

    /** Blocks the synthesis worker while chunks arrive, mirroring the native callback contract. */
    fun generate(
        text: String,
        speed: Float,
        isActive: () -> Boolean,
        timeoutMs: Long = TtsTimeout.forText(text),
        onChunk: (FloatArray) -> Unit,
    ) = generateMixed(
        text, speed, isActive, timeoutMs, onChunk,
        onPcm16 = { pcm -> onChunk(FloatArray(pcm.size) { pcm[it] / 32768f }) },
    )

    /**
     * Mixed callback form used by SpeechPlayer. Default production replies only invoke
     * [onChunk] (float); the opt-in candidate invokes [onPcm16] with final PCM16 and its real
     * OfflineTts fallback invokes [onChunk] with float audio.
     */
    fun generateMixed(
        text: String,
        speed: Float,
        isActive: () -> Boolean,
        timeoutMs: Long = TtsTimeout.forText(text),
        onChunk: (FloatArray) -> Unit,
        onPcm16: (ShortArray) -> Unit,
    ) {
        val api = await() ?: throw IOException("离线播报服务未连接")
        val token = nextToken.incrementAndGet()
        val done = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        val callback = object : ITtsCallback.Stub() {
            override fun onChunk(samples: FloatArray) {
                if (!isActive() || failure.get() != null) {
                    try { api.cancel(token) } catch (_: Throwable) {}
                    return
                }
                try {
                    onChunk(samples)
                } catch (error: Throwable) {
                    if (failure.compareAndSet(null, error)) {
                        try { api.cancel(token) } catch (_: Throwable) {}
                    }
                }
            }

            override fun onPcm16(pcmLittleEndian: ByteArray) {
                if (!isActive() || failure.get() != null) {
                    try { api.cancel(token) } catch (_: Throwable) {}
                    return
                }
                try {
                    val count = pcmLittleEndian.size / 2
                    val samples = ShortArray(count) { index ->
                        val low = pcmLittleEndian[index * 2].toInt() and 0xff
                        val high = pcmLittleEndian[index * 2 + 1].toInt() shl 8
                        (low or high).toShort()
                    }
                    onPcm16(samples)
                } catch (error: Throwable) {
                    if (failure.compareAndSet(null, error)) {
                        try { api.cancel(token) } catch (_: Throwable) {}
                    }
                }
            }

            override fun onDone() { done.countDown() }
            override fun onError(message: String?) {
                failure.compareAndSet(null, IOException(message ?: "离线播报失败"))
                done.countDown()
            }
        }
        callbacks[token] = callback
        try {
            api.generate(token, text, speed, callback)
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (!done.await(50, TimeUnit.MILLISECONDS)) {
                if (!isActive()) {
                    try { api.cancel(token) } catch (_: Throwable) {}
                    throw PlaybackCancelled()
                }
                if (failure.get() != null || SystemClock.elapsedRealtime() > deadline) {
                    try { api.cancel(token) } catch (_: Throwable) {}
                    break
                }
            }
            failure.get()?.let { throw it }
            if (!isActive()) throw PlaybackCancelled()
            if (SystemClock.elapsedRealtime() > deadline) throw IOException("离线播报服务超时")
        } finally {
            callbacks.remove(token)
        }
    }

    fun cancelActive() {
        val token = nextToken.get()
        callbacks.remove(token)
        try { service?.cancel(token) } catch (_: Throwable) {}
    }

    private fun await(timeoutMs: Long = 120_000): ITtsService? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            service?.let { return it }
            Thread.sleep(20)
        }
        return null
    }

    fun close() {
        cancelActive()
        service = null
        if (bound) {
            bound = false
            try { app.unbindService(this) } catch (_: Throwable) {}
        }
    }

    private companion object {
        // PID-scoped high bits keep ids distinct even if more than one process hosts a client.
        private val TOKEN_SEQUENCE = AtomicInteger((Process.myPid() and 0x7FFF) shl 16)
    }
}
