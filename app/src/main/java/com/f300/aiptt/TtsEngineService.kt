package com.f300.aiptt

import android.os.RemoteException
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Process
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Standalone TTS host. Runs in :tts, preloads at boot and streams float chunks over local Binder. */
class TtsEngineService : Service() {
    private val engineLock = Any()
    private val piperLock = Any()
    private val executor = VoiceThreads.single("f300-tts-service", Process.THREAD_PRIORITY_FOREGROUND)
    @Volatile private var state = "正在启动 TTS"
    private var engine: VoiceEngine? = null
    private var piper: OfflineTts? = null
    private val englishFrontend: PiperEnglishFrontend by lazy { PiperEnglishFrontend(applicationContext) }
    @Volatile private var activeToken = 0
    @Volatile private var cancelledToken = -1
    @Volatile private var failedToken = -1
    @Volatile private var callbackLimit = MAX_CALLBACK_SAMPLES
    @Volatile private var englishMaxChars = DEFAULT_ENGLISH_MAX_CHARS

    private val binder = object : ITtsService.Stub() {
        override fun getStatus(): String = state

        override fun getSampleRate(): Int = synchronized(engineLock) { ensureEngine().ensureTts().sampleRate() }

        override fun generate(token: Int, text: String, speed: Float, callback: ITtsCallback) {
            activeToken = token
            executor.execute {
                try {
                    runOrderedPipeline(token, text, speed, callback)
                    if (isActive(token)) {
                        try { callback.onDone() } catch (_: Throwable) {}
                    }
                } catch (error: Throwable) {
                    if (token == activeToken && cancelledToken != token) {
                        try { callback.onError(error.message ?: error.javaClass.simpleName) } catch (_: Throwable) {}
                    }
                }
            }
        }

        override fun cancel(token: Int) {
            if (token == activeToken) cancelledToken = token
        }

        override fun configureForBenchmark(maxCallbackSamples: Int, maxChars: Int) {
            callbackLimit = maxCallbackSamples.coerceIn(1024, 65_536)
            englishMaxChars = maxChars.coerceIn(24, 2000)
        }
    }

    private data class Utterance(val english: Boolean, val text: String)
    private sealed class Piece {
        class Chunk(val samples: FloatArray) : Piece()
        class Failure(val message: String) : Piece()
        object Done : Piece()
    }

    private fun isActive(token: Int): Boolean =
        token == activeToken && cancelledToken != token && failedToken != token

    /** Heterogeneous Matcha/Piper workers with ordered bounded prefetch. */
    private fun runOrderedPipeline(token: Int, text: String, speed: Float, callback: ITtsCallback) {
        val items = ArrayList<Utterance>()
        for (segment in LanguageSegments.split(text)) {
            if (segment.english) {
                for (utterance in LanguageSegments.splitEnglish(segment.text, englishMaxChars)) {
                    items.add(Utterance(true, utterance))
                }
            } else items.add(Utterance(false, segment.text))
        }
        if (items.isEmpty() || !isActive(token)) return
        val slots = Array(items.size) { LinkedBlockingQueue<Piece>() }
        val permits = Semaphore(PREFETCH_WINDOW)
        val chinese = items.indices.filter { !items[it].english }
        val english = items.indices.filter { items[it].english }

        fun launch(name: String, isEnglish: Boolean, indices: List<Int>) {
            if (indices.isEmpty()) return
            VoiceThreads.thread(name, Process.THREAD_PRIORITY_FOREGROUND) {
                var acquired = false
                var current = -1
                try {
                    val tts = if (isEnglish) null else synchronized(engineLock) { ensureEngine().ensureTts() }
                    for (index in indices) {
                        if (!isActive(token)) return@thread
                        while (!permits.tryAcquire(50, TimeUnit.MILLISECONDS)) {
                            if (!isActive(token)) return@thread
                        }
                        acquired = true
                        current = index
                        val utterance = items[index].text
                        val utteranceStarted = android.os.SystemClock.elapsedRealtime()
                        Log.i(TAG, "WORKER start index=$index english=$isEnglish text=$utterance")
                        if (isEnglish) {
                            val tokens = englishFrontend.tokenize(utterance)
                            if (tokens.isNotEmpty()) {
                                val audio = synchronized(piperLock) { ensurePiper() }.generateWithConfig(
                                    "",
                                    GenerationConfig(sid = 0, speed = speed, tokens = arrayOf(tokens.toTypedArray())),
                                )
                                if (!isActive(token)) return@thread
                                if (audio.samples.isNotEmpty()) slots[index].put(Piece.Chunk(audio.samples.copyOf()))
                            } else {
                                emitNativePieces(synchronized(engineLock) { ensureEngine().ensureTts() }, token, utterance, speed, slots[index])
                            }
                        } else {
                            emitNativePieces(tts!!, token, utterance, speed, slots[index])
                        }
                        if (!isActive(token)) return@thread
                        slots[index].put(Piece.Done)
                        acquired = false
                        Log.i(TAG, "WORKER done index=$index english=$isEnglish ms=${android.os.SystemClock.elapsedRealtime() - utteranceStarted}")
                    }
                } catch (error: Throwable) {
                    if (current >= 0 && acquired) {
                        failedToken = token
                        slots[current].offer(Piece.Failure(error.message ?: error.javaClass.simpleName))
                        acquired = false
                    }
                } finally {
                    if (acquired) permits.release()
                }
            }.start()
        }
        launch("f300-tts-matcha-worker", false, chinese)
        launch("f300-tts-piper-worker", true, english)

        for (index in items.indices) {
            while (true) {
                val piece = slots[index].take()
                when (piece) {
                    is Piece.Chunk -> if (!sendChunk(token, callback, piece.samples)) {
                        permits.release()
                        return
                    }
                    is Piece.Failure -> {
                        permits.release()
                        throw IllegalStateException(piece.message)
                    }
                    Piece.Done -> {
                        permits.release()
                        break
                    }
                }
            }
            if (!isActive(token)) return
        }
    }

    private fun emitNativePieces(
        tts: OfflineTts,
        token: Int,
        text: String,
        speed: Float,
        slot: LinkedBlockingQueue<Piece>,
    ) {
        var active = true
        tts.generateWithConfigAndCallback(text, GenerationConfig(sid = 0, speed = speed)) { samples ->
            if (!active || !isActive(token)) {
                0
            } else {
                try {
                    slot.put(Piece.Chunk(samples.copyOf()))
                    1
                } catch (_: Throwable) {
                    active = false
                    failedToken = token
                    slot.offer(Piece.Failure("PCM 入队失败"))
                    0
                }
            }
        }
    }

    private fun sendChunk(token: Int, callback: ITtsCallback, samples: FloatArray): Boolean {
        var offset = 0
        while (offset < samples.size) {
            if (token != activeToken || cancelledToken == token) return false
            val count = minOf(callbackLimit, samples.size - offset)
            val piece = if (offset == 0 && count == samples.size) samples else samples.copyOfRange(offset, offset + count)
            try {
                callback.onChunk(piece)
            } catch (_: RemoteException) {
                cancelledToken = token
                return false
            } catch (_: Throwable) {
                cancelledToken = token
                return false
            }
            offset += count
        }
        return true
    }

    private fun ensurePiper(): OfflineTts {
        piper?.let { return it }
        val created = OfflineTts(
            assetManager = applicationContext.assets,
            config = getOfflineTtsConfig(
                modelDir = "models/tts-piper-en",
                modelName = "en_US-lessac-low.onnx",
                // Leave CPU headroom for the concurrent Matcha worker on the four-core A7.
                numThreads = 2,
            ),
        )
        piper = created
        Log.i(TAG, "Piper English voice initialized")
        return created
    }

    override fun onCreate() {
        super.onCreate()
        EngineNotifications.start(this, NOTIFICATION_ID, CHANNEL_ID, "声谈 TTS 服务", "离线播报模型预热中")
        VoiceThreads.thread("f300-tts-service-load", Process.THREAD_PRIORITY_FOREGROUND) {
            try {
                synchronized(engineLock) { ensureEngine().ensureTts() }
                Log.i(TAG, "TTS service model ready")
            } catch (error: Throwable) {
                state = "TTS 加载失败：${error.message ?: error.javaClass.simpleName}"
                Log.e(TAG, "TTS service failed to load", error)
            }
        }.start()
        // Start English warm-up at the same moment as Matcha; do not wait for Matcha to finish.
        VoiceThreads.thread("f300-english-warm", Process.THREAD_PRIORITY_FOREGROUND) {
            try {
                val warmStarted = android.os.SystemClock.elapsedRealtime()
                val entries = englishFrontend.warmUp()
                Log.i(TAG, "English lexicon resident entries=$entries in ${android.os.SystemClock.elapsedRealtime() - warmStarted} ms")
                synchronized(piperLock) { ensurePiper() }
                Log.i(TAG, "English voice resident in ${android.os.SystemClock.elapsedRealtime() - warmStarted} ms")
            } catch (error: Throwable) {
                Log.e(TAG, "English voice warm-up failed; will retry on first English request", error)
            }
        }.start()
    }

    private fun ensureEngine(): VoiceEngine {
        engine?.let { return it }
        val created = VoiceEngine(applicationContext)
        try {
            created.ensureTts()
            engine = created
            state = "ready"
            Log.i(TAG, "TTS engine initialized")
            return created
        } catch (error: Throwable) {
            created.release()
            state = "TTS 加载失败：${error.message ?: error.javaClass.simpleName}"
            throw error
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        executor.shutdownNow()
        synchronized(engineLock) {
            engine?.release()
            engine = null
        }
        synchronized(piperLock) {
            piper?.release()
            piper = null
        }
        state = "TTS 服务已停止"
        super.onDestroy()
    }

    companion object {
        private const val TAG = "F300TtsService"
        private const val CHANNEL_ID = "tts_engine"
        private const val NOTIFICATION_ID = 3102
        // 16,384 float samples = 64 KiB PCM float, about 1.02 s at 16 kHz: safely below Binder's 1 MiB limit.
        private const val MAX_CALLBACK_SAMPLES = 16_384
        private const val DEFAULT_ENGLISH_MAX_CHARS = 80
        private const val PREFETCH_WINDOW = 4
    }
}
