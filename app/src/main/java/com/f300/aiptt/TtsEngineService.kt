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
import com.f300.aiptt.piperstream.PiperStreamingController
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap

/** Standalone TTS host. Runs in :tts, preloads at boot and streams float chunks over local Binder. */
class TtsEngineService : Service() {
    private val engineLock = Any()
    private val piperLock = Any()
    private val executor = VoiceThreads.single("f300-tts-service", Process.THREAD_PRIORITY_FOREGROUND)
    @Volatile private var state = "正在启动 TTS"
    private var engine: VoiceEngine? = null
    private var piper: OfflineTts? = null
    private val fillerBank = PcmFillerBank()
    private val englishFrontend: PiperEnglishFrontend by lazy { PiperEnglishFrontend(applicationContext) }
    // Default-off candidate. Constructing this host does not load JNI, ORT sessions or models.
    private val piperStreaming: PiperStreamingHost by lazy {
        PiperStreamingHost(applicationContext) { synchronized(piperLock) { ensurePiper() } }
    }
    private val candidateRequests = ConcurrentHashMap<Int, Long>()
    private val requests = ConcurrentHashMap<Int, RequestState>()
    @Volatile private var activeRequest: RequestState? = null
    // Serialises native OfflineTts calls. A cancelled worker may still be unwinding its current
    // native batch while the next request is dispatched; the next worker must not enter the same
    // native session concurrently.
    private val synthesisLock = Any()
    @Volatile private var callbackLimit = MAX_CALLBACK_SAMPLES
    @Volatile private var englishMaxChars = DEFAULT_ENGLISH_MAX_CHARS

    private class RequestState(val token: Int, val callback: ITtsCallback) {
        @Volatile var cancelled = false
        @Volatile var failed = false
        @Volatile var terminal = false
        @Volatile var error: Throwable? = null
        val active: Boolean get() = !cancelled && !failed && !terminal

        @Synchronized fun fail(cause: Throwable) {
            if (error == null) error = cause
            failed = true
        }
    }

    private val binder = object : ITtsService.Stub() {
        override fun getStatus(): String = state

        override fun getSampleRate(): Int = synchronized(engineLock) { ensureEngine().ensureTts().sampleRate() }

        override fun generate(token: Int, text: String, speed: Float, callback: ITtsCallback) {
            val request = RequestState(token, callback)
            requests[token] = request
            val previous = activeRequest
            activeRequest = request
            // A new request always supersedes the one currently being synthesised. Cancellation
            // is per request; there is no sticky global token flag to poison later requests.
            if (previous != null && previous !== request) {
                val wasActive = previous.active
                val cancelled = cancelRequest(previous)
                if (wasActive && cancelled) {
                    // Wake a client that is still waiting on the superseded request instead of
                    // leaving it blocked until its full request timeout.
                    previous.terminal = true
                    try { previous.callback.onError("请求已被新的播报取代") } catch (_: Throwable) {}
                }
            }
            try {
                executor.execute {
                    try {
                        runOrderedPipeline(request, text, speed)
                        if (request.active) {
                            request.terminal = true
                            try { callback.onDone() } catch (_: Throwable) {}
                        }
                    } catch (_: InterruptedException) {
                        cancelRequest(request)
                        Thread.currentThread().interrupt()
                    } catch (error: Throwable) {
                        if (!request.cancelled) {
                            request.fail(error)
                            try { callback.onError(error.message ?: error.javaClass.simpleName) } catch (_: Throwable) {}
                        }
                    } finally {
                        if (activeRequest === request) activeRequest = null
                        requests.remove(token, request)
                    }
                }
            } catch (error: Throwable) {
                if (activeRequest === request) activeRequest = null
                requests.remove(token, request)
                try { callback.onError(error.message ?: "TTS 服务已停止") } catch (_: Throwable) {}
            }
        }

        override fun cancel(token: Int) {
            requests[token]?.let { cancelRequest(it) }
        }

        override fun configureForBenchmark(maxCallbackSamples: Int, maxChars: Int) {
            requireCandidate()
            callbackLimit = maxCallbackSamples.coerceIn(1024, 65_536)
            englishMaxChars = maxChars.coerceIn(24, 2000)
        }

        override fun configurePiperStreaming(mode: Int) {
            requireCandidate()
            piperStreaming.configure(mode)
        }

        override fun preloadPiperStreaming(): String {
            requireCandidate()
            return piperStreaming.preload()
        }

        override fun getPiperStreamingDiagnostics(): String =
            if (BuildConfig.PIPER_STREAMING_CANDIDATE) piperStreaming.diagnosticsJson() else "{}"

        override fun setPiperStreamingTestFault(fault: Int) {
            if (BuildConfig.PIPER_STREAMING_CANDIDATE) piperStreaming.setTestFault(fault)
        }

        override fun setPiperStreamingTestThermal(cpuC: Double, batteryC: Double) {
            if (BuildConfig.PIPER_STREAMING_CANDIDATE) piperStreaming.setTestThermalOverride(cpuC, batteryC)
        }
    }

    private fun requireCandidate() {
        check(BuildConfig.PIPER_STREAMING_CANDIDATE) { "Piper streaming candidate is available only in debug builds" }
    }

    private data class Utterance(val english: Boolean, val text: String)
    private sealed class Piece {
        class Chunk(val samples: FloatArray) : Piece()
        class Pcm16(val samples: ShortArray) : Piece()
        class Failure(val message: String) : Piece()
        object Done : Piece()
    }

    private fun cancelRequest(request: RequestState): Boolean {
        if (request.failed || request.terminal) return false
        request.cancelled = true
        candidateRequests[request.token]?.let { piperStreaming.cancel(it) }
        return true
    }

    /** Heterogeneous Matcha/Piper workers with ordered bounded prefetch. */
    private fun runOrderedPipeline(request: RequestState, text: String, speed: Float) {
        val items = ArrayList<Utterance>()
        // Phone/ID-like digit runs become English digit groups with sentence breaks so each group
        // is synthesized as a short utterance (Round 107: bare/commas-only runs were unintelligible).
        val expandedText = LanguageSegments.expandPhoneNumbers(text)
        for (segment in LanguageSegments.split(expandedText)) {
            if (segment.english) {
                for (utterance in LanguageSegments.splitEnglish(segment.text, englishMaxChars)) {
                    items.add(Utterance(true, utterance))
                }
            } else items.add(Utterance(false, segment.text))
        }
        // Sentence-window streaming is a pure-Chinese long-document optimization. Mixed requests
        // already pay per-language hand-offs; splitting their Chinese spans again only added calls
        // (measured ~+2.5% synthesis time on the long Slack/mail work document), so keep Round 7
        // segmentation for mixed requests.
        if (items.isNotEmpty() && items.none { it.english }) {
            val windows = ArrayList<Utterance>(items.size)
            for (item in items) for (chunk in LanguageSegments.splitChinese(item.text)) windows.add(Utterance(false, chunk))
            items.clear()
            items.addAll(windows)
        } else if (items.isNotEmpty() && !items[0].english && items[0].text.length > 100) {
            // Mixed requests whose first output is a long Chinese span (bilingual article/news):
            // only split that leading span for a quick first clause; leave all later items on the
            // Round 7 path so hand-off overhead does not regress mixed work/chat.
            val windows = LanguageSegments.splitChinese(items[0].text, firstMaxChars = 12, threshold = 40)
            if (windows.size > 1) {
                items.removeAt(0)
                items.addAll(0, windows.map { Utterance(false, it) })
            }
        }
        if (items.isEmpty() || !request.active) return
        val slots = Array(items.size) { LinkedBlockingQueue<Piece>() }
        val permits = Semaphore(PREFETCH_WINDOW)
        val chinese = items.indices.filter { !items[it].english }
        val english = items.indices.filter { items[it].english }
        val workers = CopyOnWriteArrayList<Thread>()
        // Operator switch (private config fillerEnabled, default on). Reading the small config
        // here keeps the hot synthesis path unchanged when fillers are disabled.
        val fillerEnabled = runCatching { AppConfig.load(applicationContext).fillerEnabled }.getOrDefault(true)

        fun launch(name: String, isEnglish: Boolean, indices: Iterable<Int>, perItemLanguage: Boolean = false) {
            if (indices.none()) return
            val worker = VoiceThreads.thread(name, Process.THREAD_PRIORITY_FOREGROUND) {
                var acquired = false
                var current = -1
                var enqueuedSamples = 0L
                var lastChars = 0
                var lastSynthMs = 0.0
                val pacingStartMs = android.os.SystemClock.elapsedRealtime()
                try {
                    val tts = if (isEnglish) null else synchronized(engineLock) { ensureEngine().ensureTts() }
                    for (index in indices) {
                        if (!request.active) return@thread
                        while (!permits.tryAcquire(50, TimeUnit.MILLISECONDS)) {
                            if (!request.active) return@thread
                        }
                        acquired = true
                        current = index
                        val utterance = items[index].text
                        val spokenEnglish = if (perItemLanguage) items[index].english else isEnglish
                        // Long pure-Chinese interactive replies use closed-loop, just-in-time cached
                        // filler. We track audio enqueued versus elapsed wall time (an immediate-play
                        // buffer) and predict the next window's synthesis time from the previous
                        // window. If the buffer cannot cover that prediction plus safety reserve,
                        // same-language cached thinking phrases are queued BEFORE starting Matcha.
                        val pacingLanguage = TtsFillerPolicy.pacingLanguage(perItemLanguage, isEnglish, spokenEnglish)
                        // Interactive filler pacing is only for long multi-sentence replies.
                        // Two-sentence greetings/evaluation prompts must stay verbatim; otherwise
                        // even a short English quality sample receives cached thinking phrases.
                        val longInteractiveReply = TtsFillerPolicy.longInteractiveReply(items.size, items.sumOf { it.text.length })
                        if (fillerEnabled && pacingLanguage != null && longInteractiveReply) {
                            val firstIndex = indices.first()
                            val gap = index - firstIndex
                            if (gap == 0) {
                                val initialMs = TtsFillerPolicy.initialFillerMs(pacingLanguage)
                                fillerBank.compose(pacingLanguage, initialMs, maxClips = TtsFillerPolicy.MAX_PREFIX_CLIPS, startIndex = 0)?.let { filler ->
                                    slots[index].put(Piece.Chunk(filler))
                                    enqueuedSamples += filler.size
                                    Log.i(TAG, "PACING lang=$pacingLanguage gap=0 fillerMs=${filler.size * 1000L / 16000}")
                                }
                            } else {
                                val elapsedMs = android.os.SystemClock.elapsedRealtime() - pacingStartMs
                                val bufferedMs = enqueuedSamples * 1000.0 / 16000.0 - elapsedMs
                                // Conservative upper-confidence estimate: Round16's 500 ms reserve
                                // still under-predicted two long windows and left 1.33 s / 1.67 s gaps.
                                // Add 2 s reserve and slightly steeper per-char cost; fillers are cached
                                // and only inserted when projected buffer would fall below target.
                                val slopeMsPerChar = if (pacingLanguage == "en") 180.0 else 200.0
                                val predictedMs = maxOf(2_500.0, lastSynthMs + (utterance.length - lastChars) * slopeMsPerChar)
                                val wantedMs = predictedMs + 2_500.0 - bufferedMs
                                if (wantedMs > 0.0) {
                                    fillerBank.compose(pacingLanguage, kotlin.math.ceil(wantedMs).toLong(), maxClips = TtsFillerPolicy.MAX_GAP_CLIPS, startIndex = gap + 1)?.let { filler ->
                                        slots[index].put(Piece.Chunk(filler))
                                        enqueuedSamples += filler.size
                                        Log.i(TAG, "PACING lang=$pacingLanguage gap=$gap chars=${utterance.length} elapsedMs=$elapsedMs bufferedMs=${bufferedMs.toLong()} predictedMs=${predictedMs.toLong()} insertedFillerMs=${filler.size * 1000L / 16000}")
                                    }
                                }
                            }
                        }
                        val utteranceStarted = android.os.SystemClock.elapsedRealtime()
                        // Never write the assistant reply text itself to logcat.
                        Log.i(TAG, "WORKER start index=$index english=$spokenEnglish chars=${utterance.length}")
                        if (spokenEnglish) {
                            val tokens = englishFrontend.tokenize(utterance)
                            if (tokens.isNotEmpty()) {
                                if (piperStreaming.isEnabled()) {
                                    emitPiperStreaming(request, tokens, speed, slots[index])
                                } else {
                                    val piper = synchronized(piperLock) { ensurePiper() }
                                    val audio = synchronized(synthesisLock) {
                                        piper.generateWithConfig(
                                            "",
                                            GenerationConfig(sid = 0, speed = speed, tokens = arrayOf(tokens.toTypedArray())),
                                        )
                                    }
                                    if (!request.active) return@thread
                                    if (audio.samples.isNotEmpty()) slots[index].put(Piece.Chunk(PcmPlayback.matchSpeechLevel(audio.samples)))
                                }
                            } else {
                                val native = synchronized(engineLock) { ensureEngine().ensureTts() }
                                synchronized(synthesisLock) { emitNativePieces(native, request, utterance, speed, slots[index]) }
                            }
                        } else {
                            synchronized(synthesisLock) {
                                emitNativePieces(tts!!, request, utterance, speed, slots[index]) { samples -> enqueuedSamples += samples }
                            }
                        }
                        if (!request.active) return@thread
                        slots[index].put(Piece.Done)
                        acquired = false
                        val synthesisMs = android.os.SystemClock.elapsedRealtime() - utteranceStarted
                        lastChars = utterance.length
                        lastSynthMs = synthesisMs.toDouble()
                        Log.i(TAG, "WORKER done index=$index english=$spokenEnglish ms=$synthesisMs")
                    }
                } catch (error: Throwable) {
                    request.fail(error)
                    if (current >= 0) slots[current].offer(Piece.Failure(error.message ?: error.javaClass.simpleName))
                } finally {
                    if (acquired) permits.release()
                }
            }
            workers.add(worker)
            worker.start()
        }
        if (chinese.isNotEmpty() && english.isNotEmpty()) {
            // Both neural TTS sessions use four intra-op threads on a four-core A7. Running the
            // Matcha and Piper workers simultaneously oversubscribes the CPU, evicts their weights
            // and roughly doubles end-to-end synthesis RTF for mixed text. Language runs in original
            // order on one worker instead: each engine still gets all four cores, and the ordered
            // slots keep prefetch/cancellation behaviour unchanged.
            launch("f300-tts-mixed-serial-worker", false, items.indices, perItemLanguage = true)
        } else {
            launch("f300-tts-matcha-worker", false, chinese)
            launch("f300-tts-piper-worker", true, english)
        }

        try {
            for (index in items.indices) {
                while (true) {
                    // Never block the single service executor indefinitely on a worker slot.
                    // Cancellation, a worker error or a dead Binder callback must end this task
                    // so the next generate() can run.
                    val piece = slots[index].poll(50, TimeUnit.MILLISECONDS)
                    if (piece == null) {
                        if (!request.active) {
                            request.error?.let { throw it }
                            return
                        }
                        continue
                    }
                    when (piece) {
                        is Piece.Chunk -> if (!sendChunk(request, piece.samples)) return
                        is Piece.Pcm16 -> if (!sendPcm16(request, piece.samples)) return
                        is Piece.Failure -> {
                            val failure = IllegalStateException(piece.message)
                            request.fail(failure)
                            throw failure
                        }
                        Piece.Done -> {
                            permits.release()
                            break
                        }
                    }
                }
                if (!request.active) {
                    request.error?.let { throw it }
                    return
                }
            }
        } finally {
            if (!request.active) {
                if (!request.failed) cancelRequest(request)
                candidateRequests[request.token]?.let { piperStreaming.cancel(it) }
                // Give in-flight workers a bounded chance to unwind before the next request is
                // dispatched. synthesisLock still protects the native session if one is slow.
                val deadline = android.os.SystemClock.elapsedRealtime() + WORKER_JOIN_TIMEOUT_MS
                for (worker in workers) {
                    val remaining = deadline - android.os.SystemClock.elapsedRealtime()
                    if (remaining <= 0) break
                    try { worker.join(remaining) } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
                val alive = workers.count { it.isAlive }
                if (alive > 0) Log.w(TAG, "WORKER shutdown still waiting workers=$alive")
            }
        }
    }

    /**
     * Routes one English utterance through the opt-in candidate and translates its outcome back
     * into the existing ordered Piece pipeline. Raw PCM16 is final and bypasses float processing;
     * real OfflineTts fallback audio is emitted as float chunks through the existing path.
     */
    private fun emitPiperStreaming(
        request: RequestState,
        tokens: List<String>,
        speed: Float,
        slot: LinkedBlockingQueue<Piece>,
    ) {
        val token = request.token
        var terminal = false
        fun finish(piece: Piece) {
            if (!terminal) {
                terminal = true
                slot.offer(piece)
            }
        }
        val ids = try {
            englishFrontend.phonemeIds(tokens)
        } catch (error: Throwable) {
            finish(Piece.Failure(error.message ?: error.javaClass.simpleName))
            return
        }
        val submission = try {
            piperStreaming.submit(
                token,
                tokens.toTypedArray(),
                ids,
                speed,
                piperStreaming.selectedMode(),
                onPcm16 = { pcm -> slot.offer(Piece.Pcm16(pcm)) },
                onFallback = { samples -> slot.offer(Piece.Chunk(samples)) },
            )
        } catch (error: Throwable) {
            finish(Piece.Failure(error.message ?: error.javaClass.simpleName))
            return
        }
        if (submission == null) {
            finish(Piece.Failure("Piper streaming candidate queue is full"))
            return
        }
        candidateRequests[token] = submission.requestId
        if (!request.active) piperStreaming.cancel(submission.requestId)
        try {
            val outcome = submission.future.get(CANDIDATE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            when (outcome.status) {
                PiperStreamingController.Outcome.Status.COMPLETED,
                PiperStreamingController.Outcome.Status.FALLBACK_COMPLETED -> finish(Piece.Done)
                PiperStreamingController.Outcome.Status.CANCELLED -> {
                    if (outcome.reason.startsWith("user_cancelled") || outcome.reason == "controller_closed") {
                        finish(Piece.Done)
                    } else {
                        finish(Piece.Failure(outcome.reason))
                    }
                }
                PiperStreamingController.Outcome.Status.FAILED,
                PiperStreamingController.Outcome.Status.FALLBACK_FAILED -> finish(Piece.Failure(outcome.reason))
            }
        } catch (_: java.util.concurrent.TimeoutException) {
            piperStreaming.cancel(submission.requestId)
            finish(Piece.Failure("Piper streaming candidate timed out"))
        } catch (_: InterruptedException) {
            piperStreaming.cancel(submission.requestId)
            Thread.currentThread().interrupt()
            finish(Piece.Failure("Piper streaming candidate interrupted"))
        } catch (error: Throwable) {
            piperStreaming.cancel(submission.requestId)
            finish(Piece.Failure(error.message ?: error.javaClass.simpleName))
        } finally {
            candidateRequests.remove(token, submission.requestId)
        }
    }

    private fun sendPcm16(request: RequestState, samples: ShortArray): Boolean {
        if (samples.isEmpty()) return true
        if (!request.active) return false
        val bytes = ByteArray(samples.size * 2)
        for (index in samples.indices) {
            val value = samples[index].toInt()
            bytes[index * 2] = (value and 0xff).toByte()
            bytes[index * 2 + 1] = ((value shr 8) and 0xff).toByte()
        }
        try {
            request.callback.onPcm16(bytes)
        } catch (_: RemoteException) {
            cancelRequest(request)
            return false
        } catch (_: Throwable) {
            cancelRequest(request)
            return false
        }
        return true
    }

    private fun emitNativePieces(
        tts: OfflineTts,
        request: RequestState,
        text: String,
        speed: Float,
        slot: LinkedBlockingQueue<Piece>,
        onEnqueued: ((Int) -> Unit)? = null,
    ) {
        var active = true
        tts.generateWithConfigAndCallback(text, GenerationConfig(sid = 0, speed = speed)) { samples ->
            if (!active || !request.active) {
                0
            } else {
                try {
                    slot.put(Piece.Chunk(samples.copyOf()))
                    onEnqueued?.invoke(samples.size)
                    1
                } catch (_: Throwable) {
                    active = false
                    request.fail(IllegalStateException("PCM 入队失败"))
                    slot.offer(Piece.Failure("PCM 入队失败"))
                    0
                }
            }
        }
    }

    private fun sendChunk(request: RequestState, samples: FloatArray): Boolean {
        var offset = 0
        while (offset < samples.size) {
            if (!request.active) return false
            val count = minOf(callbackLimit, samples.size - offset)
            val piece = if (offset == 0 && count == samples.size) samples else samples.copyOfRange(offset, offset + count)
            try {
                request.callback.onChunk(piece)
            } catch (_: RemoteException) {
                cancelRequest(request)
                return false
            } catch (_: Throwable) {
                cancelRequest(request)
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
                numThreads = PIPER_THREADS,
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
                val tts = synchronized(engineLock) { ensureEngine(markReady = false).ensureTts() }
                // Complete the real Matcha warm-up/filler synthesis before advertising readiness.
                // This avoids the first user sentence sharing CPU/cache with background warm-up.
                warmFillers(tts)
                state = "ready"
                Log.i(TAG, "TTS service model ready after filler warm-up")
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
                val piper = synchronized(piperLock) { ensurePiper() }
                Log.i(TAG, "English voice resident in ${android.os.SystemClock.elapsedRealtime() - warmStarted} ms")
                // English filler warm-up is opt-in: five Piper passes (tens of seconds on A7)
                // were still running when the first Chinese request arrived and caused a measured
                // 10 s cold-request spike. Production English still uses Piper directly; only
                // warm the Chinese Matcha filler bank unless an English interactive bank is
                // explicitly requested by a validated routing candidate.
            } catch (error: Throwable) {
                Log.e(TAG, "English voice warm-up failed; will retry on first English request", error)
            }
        }.start()
    }

    private fun ensureEngine(markReady: Boolean = true): VoiceEngine {
        engine?.let { return it }
        val created = VoiceEngine(applicationContext)
        try {
            created.ensureTts()
            engine = created
            if (markReady) state = "ready"
            Log.i(TAG, "TTS engine initialized")
            return created
        } catch (error: Throwable) {
            created.release()
            state = "TTS 加载失败：${error.message ?: error.javaClass.simpleName}"
            throw error
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    /** Pre-render short neutral Chinese thinking fillers once; playback never synthesizes on demand. */
    private fun warmFillers(tts: OfflineTts) {
        val started = android.os.SystemClock.elapsedRealtime()
        var stored = 0
        for (text in FILLER_TEXTS) {
            try {
                val audio = tts.generateWithConfig(text, GenerationConfig(sid = 0, speed = 0.9f))
                if (fillerBank.add("zh", text, audio.samples, tts.sampleRate())) stored++
            } catch (error: Throwable) {
                Log.w(TAG, "Filler warm-up skipped: $text", error)
            }
        }
        Log.i(TAG, "Filler bank resident zh=$stored clips duration=${fillerBank.totalDurationMs("zh")} ms in ${android.os.SystemClock.elapsedRealtime() - started} ms")
    }

    /** Same-language English thinking fillers, generated once by the resident Piper voice. */
    private fun warmEnglishFillers(piper: OfflineTts) {
        val started = android.os.SystemClock.elapsedRealtime()
        var stored = 0
        for (text in ENGLISH_FILLER_TEXTS) {
            try {
                val tokens = englishFrontend.tokenize(text)
                if (tokens.isEmpty()) continue
                val audio = piper.generateWithConfig("", GenerationConfig(sid = 0, speed = 0.95f, tokens = arrayOf(tokens.toTypedArray())))
                val leveled = PcmPlayback.matchSpeechLevel(audio.samples)
                if (fillerBank.add("en", text, leveled, piper.sampleRate())) stored++
            } catch (error: Throwable) {
                Log.w(TAG, "English filler warm-up skipped: $text", error)
            }
        }
        Log.i(TAG, "Filler bank resident en=$stored clips duration=${fillerBank.totalDurationMs("en")} ms in ${android.os.SystemClock.elapsedRealtime() - started} ms")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        activeRequest?.let { cancelRequest(it) }
        try {
            piperStreaming.close()
        } catch (error: Throwable) {
            Log.w(TAG, "Piper streaming candidate shutdown failed", error)
        }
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
        private const val PIPER_THREADS = 4
        private const val CANDIDATE_TIMEOUT_SECONDS = 180L
        private const val WORKER_JOIN_TIMEOUT_MS = 8_000L
        private val FILLER_TEXTS = listOf("嗯……让我想一想……", "这个嘛……我看一下……", "好的，稍微等一下……")
        private val ENGLISH_FILLER_TEXTS = listOf(
            "Well, let me think about that for a moment.",
            "Hmm, that is a good question.",
            "Okay, just a second.",
            "Let me see what I can do.",
            "Right, I am checking on that.",
        )
    }
}
