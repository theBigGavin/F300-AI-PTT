package com.f300.aiptt

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal data class StreamChunkTiming(
    val index: Int,
    val text: String,
    val sampleRate: Int,
    val samples: Int,
    val synthesisStartedAtMs: Long,
    val synthesizedAtMs: Long,
    val writeStartedAtMs: Long,
    val writesFinishedAtMs: Long,
    val bufferedFramesBeforeWrite: Long,
    val starvedBeforeWrite: Boolean,
    val rawPcm16: Boolean = false,
    val underrunsBeforeWrite: Int = 0,
    val underrunsAfterWrite: Int = 0,
)

/** Serial Matcha synthesis with bounded playback buffering and deterministic interruption. */
class SpeechPlayer(
    internal val onPlaybackStarted: () -> Unit = {},
) {
    internal var onStreamChunk: ((StreamChunkTiming) -> Unit)? = null
    /** Instrumentation hook: exact final PCM16 chunks delivered by the opt-in candidate. */
    internal var onRawPcm16: ((ShortArray) -> Unit)? = null
    /**
     * Real playback telemetry for the UI: played/total milliseconds at the 16 kHz output and the
     * RMS amplitude (0..1) of the audio currently leaving the AudioTrack. Invoked from a daemon
     * meter thread roughly every 70 ms while playback is active.
     */
    internal var onPlaybackProgress: ((playedMs: Long, totalMs: Long, level: Float) -> Unit)? = null
    private val executor = VoiceThreads.single("f300-speech-synthesis", Process.THREAD_PRIORITY_FOREGROUND)
    @Volatile private var stopped = true
    @Volatile private var track: AudioTrack? = null
    @Volatile private var remote: TtsClient? = null
    private var generation = 0

    private data class PreparedAudio(
        val samples: ShortArray,
        val sampleRate: Int,
        val text: String,
        val synthesisStartedAtMs: Long,
        val synthesizedAtMs: Long,
        val rawPcm16: Boolean = false,
    )

    private data class IndexedAudio(val index: Int, val audio: PreparedAudio)

    fun speak(tts: OfflineTts, text: String, onFinished: (Boolean) -> Unit, onError: (String) -> Unit) {
        submit(onFinished, onError) { isActive -> playMatcha(tts, text, isActive) }
    }

    /** Production path: synthesis lives in the independent :tts process, playback stays local. */
    fun speak(client: TtsClient, text: String, onFinished: (Boolean) -> Unit, onError: (String) -> Unit) {
        submit(onFinished, onError) { isActive -> playRemote(client, text, isActive) }
    }

    private fun playRemote(client: TtsClient, text: String, isActive: () -> Boolean) {
        if (text.isBlank()) return
        remote = client
        val sampleRate = client.sampleRate()
        val producedMs = AtomicLong(0L)
        // producedMs is the length of audio synthesized so far (including chunks still queued for
        // playback), so it approximates the final reply duration much earlier than framesWritten.
        val playback = ContinuousPlayback { producedMs.get() }
        val rawFirstChunkSeen = AtomicBoolean(false)
        val targetBufferMs = targetBufferMs(text)
        try {
            var index = 0
            var synthesisStartedAtMs = SystemClock.elapsedRealtime()
            BoundedPipeline.run<IndexedAudio>(
                // Keep synthesizing ahead of AudioTrack instead of stalling the :tts Binder
                // callback after two chunks. The voice workers can produce several future
                // sentences while the consumer is inside a blocking AudioTrack.write().
                capacity = 32,
                isActive = isActive,
                // Do not expose the first syllable and then run dry between sentences. Once
                // five seconds of PCM are buffered playback starts, or immediately when the
                // whole (short) reply has already finished synthesizing.
                startWhen = { producerFinished ->
                    // Final PCM16 from the candidate already carries production gain/limiting.
                    // The a12 first chunk is 176 frames (2.816 s) or a whole short utterance, so
                    // starting on its arrival preserves early audio while the next chunk decodes.
                    producerFinished || rawFirstChunkSeen.get() || producedMs.get() >= targetBufferMs
                },
                consumerStarter = { task ->
                    VoiceThreads.thread("f300-audio-playback", Process.THREAD_PRIORITY_URGENT_AUDIO) { task.run() }
                },
                produce = { emit, active ->
                    // R204: synthesize short natural clauses rather than the full reply as one
                    // blocking request. First audio can start after the short opening clause;
                    // subsequent clauses are synthesized while earlier audio plays.
                    val pieces = if (STREAM_WHOLE_EXPERIMENT) listOf(text) else LowLatencySpeechSegments.split(text)
                    for ((pieceIndex, piece) in pieces.withIndex()) {
                        if (!active()) throw PlaybackCancelled()
                        if (pieceIndex > 0) synthesisStartedAtMs = SystemClock.elapsedRealtime()
                        client.generateMixed(
                                piece,
                                1.0f,
                                active,
                                timeoutMs = TtsTimeout.forText(piece),
                                onChunk = { samples ->
                                    val synthesizedAtMs = SystemClock.elapsedRealtime()
                                    rawFirstChunkSeen.set(true)
                                    producedMs.addAndGet(samples.size * 1000L / sampleRate.coerceAtLeast(1))
                                    emit(IndexedAudio(index++, PreparedAudio(
                                        PcmPlayback.prepare(samples, sampleRate),
                                        sampleRate,
                                        text,
                                        synthesisStartedAtMs,
                                        synthesizedAtMs,
                                    )))
                                    synthesisStartedAtMs = SystemClock.elapsedRealtime()
                                },
                                onPcm16 = { pcm ->
                                    val synthesizedAtMs = SystemClock.elapsedRealtime()
                                    rawFirstChunkSeen.set(true)
                                    producedMs.addAndGet(pcm.size * 1000L / sampleRate.coerceAtLeast(1))
                                    emit(IndexedAudio(index++, PreparedAudio(
                                        pcm,
                                        sampleRate,
                                        text,
                                        synthesisStartedAtMs,
                                        synthesizedAtMs,
                                        rawPcm16 = true,
                                    )))
                                    synthesisStartedAtMs = SystemClock.elapsedRealtime()
                                },
                        )
                    }
                },
                consume = { indexed, active -> playback.write(indexed, active) },
            )
            Log.i("F300Audio", "Remote TTS reply finished, chunks=$index")
        } finally {
            if (remote === client) remote = null
            playback.close(isActive())
        }
    }

    private fun playMatcha(tts: OfflineTts, text: String, isActive: () -> Boolean) {
        if (text.isBlank()) return
        val playback = ContinuousPlayback()
        try {
            var index = 0
            var synthesisStartedAtMs = SystemClock.elapsedRealtime()
            BoundedPipeline.run<IndexedAudio>(
                capacity = 2,
                isActive = isActive,
                consumerStarter = { task ->
                    VoiceThreads.thread("f300-audio-playback", Process.THREAD_PRIORITY_URGENT_AUDIO) {
                        task.run()
                    }
                },
                produce = { emit, active ->
                    generateMatcha(tts, text, active) { samples ->
                        val synthesizedAtMs = SystemClock.elapsedRealtime()
                        emit(IndexedAudio(index++, PreparedAudio(
                            PcmPlayback.prepare(samples, tts.sampleRate()),
                            tts.sampleRate(),
                            text,
                            synthesisStartedAtMs,
                            synthesizedAtMs,
                        )))
                        synthesisStartedAtMs = SystemClock.elapsedRealtime()
                    }
                },
                consume = { indexed, active -> playback.write(indexed, active) },
            )
        } finally {
            playback.close(isActive())
        }
    }

    private fun submit(
        onFinished: (Boolean) -> Unit,
        onError: (String) -> Unit,
        playback: (() -> Boolean) -> Unit,
    ) {
        stop()
        stopped = false
        val ticket = ++generation
        executor.execute {
            val isActive = { !stopped && ticket == generation }
            try {
                playback(isActive)
                onFinished(isActive())
            } catch (_: PlaybackCancelled) {
                onFinished(false)
            } catch (error: Exception) {
                if (isActive()) onError(error.message ?: "离线播报失败") else onFinished(false)
            }
        }
    }

    /** Sherpa emits one callback per native sentence batch; this is not frame-level streaming. */
    private fun generateMatcha(
        tts: OfflineTts,
        text: String,
        isActive: () -> Boolean,
        onChunk: (FloatArray) -> Unit,
    ) {
        val startedAt = SystemClock.elapsedRealtime()
        var total = 0
        var chunkCount = 0
        var callbackFailure: Throwable? = null
        tts.generateWithConfigAndCallback(text, GenerationConfig(sid = 0, speed = 1.0f)) { samples ->
            if (!isActive() || callbackFailure != null) {
                0
            } else {
                try {
                    // Native owns this buffer; retain a copy until the consumer finishes writing it.
                    onChunk(samples.copyOf())
                    total += samples.size
                    chunkCount++
                    1
                } catch (error: Throwable) {
                    callbackFailure = error
                    0
                }
            }
        }
        callbackFailure?.let { throw it }
        if (!isActive()) throw PlaybackCancelled()
        Log.i(
            "F300Audio",
            "Matcha synthesized in ${SystemClock.elapsedRealtime() - startedAt} ms, " +
                "chunks=$chunkCount samples=$total",
        )
    }

    /** One AudioTrack per reply; chunk boundaries never stop or drain the output. */
    private inner class ContinuousPlayback(private val producedMs: () -> Long = { -1L }) {
        private var audioTrack: AudioTrack? = null
        private var started = false
        @Volatile private var framesWritten = 0L
        @Volatile private var closed = false
        private var meterThread: Thread? = null
        private val ring = ShortArray(RING_FRAMES)
        private val ringMask = RING_FRAMES - 1

        fun write(indexed: IndexedAudio, isActive: () -> Boolean) {
            val audio = indexed.audio
            if (audio.samples.isEmpty()) return
            if (!isActive()) throw PlaybackCancelled()
            val samples = PcmResampler.to16k(audio.samples, audio.sampleRate)
            // Keep the most recent 2 s of played PCM so the meter can measure the RMS of the audio
            // actually leaving AudioTrack (not a synthesis-ahead buffer).
            for (i in samples.indices) {
                val frame = framesWritten + i
                ring[(frame and ringMask.toLong()).toInt()] = samples[i]
            }
            val output = audioTrack ?: createTrack(PcmResampler.OUTPUT_SAMPLE_RATE).also {
                audioTrack = it
                track = it
            }
            val hadStarted = started
            val bufferedBefore = if (hadStarted) framesWritten - headPosition(output) else 0L
            val underrunsBefore = try { output.underrunCount } catch (_: Throwable) { 0 }
            val writeStartedAtMs = SystemClock.elapsedRealtime()
            if (audio.rawPcm16) onRawPcm16?.invoke(samples)
            var offset = 0
            if (!started) {
                val initial = minOf(samples.size, PcmResampler.OUTPUT_SAMPLE_RATE / 4)
                offset += write(output, samples, 0, initial)
                output.play()
                started = true
                onPlaybackStarted()
                startMeter(output, isActive)
            }
            while (isActive() && offset < samples.size) {
                val count = minOf(4096, samples.size - offset)
                offset += write(output, samples, offset, count)
            }
            if (!isActive()) throw PlaybackCancelled()
            framesWritten += samples.size
            val underrunsAfter = try { output.underrunCount } catch (_: Throwable) { underrunsBefore }
            onStreamChunk?.invoke(StreamChunkTiming(
                index = indexed.index,
                text = audio.text,
                sampleRate = audio.sampleRate,
                samples = audio.samples.size,
                synthesisStartedAtMs = audio.synthesisStartedAtMs,
                synthesizedAtMs = audio.synthesizedAtMs,
                writeStartedAtMs = writeStartedAtMs,
                writesFinishedAtMs = SystemClock.elapsedRealtime(),
                bufferedFramesBeforeWrite = bufferedBefore,
                starvedBeforeWrite = hadStarted && bufferedBefore <= 0,
                rawPcm16 = audio.rawPcm16,
                underrunsBeforeWrite = underrunsBefore,
                underrunsAfterWrite = underrunsAfter,
            ))
        }

        fun close(isActive: Boolean) {
            val output = audioTrack ?: return
            try {
                if (isActive && started) {
                    val deadline = SystemClock.elapsedRealtime() +
                        framesWritten * 1000L / PcmResampler.OUTPUT_SAMPLE_RATE + 2_000
                    while (isActive && headPosition(output) < framesWritten &&
                        SystemClock.elapsedRealtime() < deadline) {
                        SystemClock.sleep(20)
                    }
                    if (isActive) output.stop()
                }
            } finally {
                closed = true
                meterThread?.let { thread ->
                    thread.interrupt()
                    try { thread.join(150) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                }
                meterThread = null
                try { output.release() } catch (_: Exception) {}
                if (track === output) track = null
                audioTrack = null
            }
        }

        private fun startMeter(output: AudioTrack, isActive: () -> Boolean) {
            val callback = onPlaybackProgress ?: return
            meterThread = Thread({
                while (!closed && isActive()) {
                    try {
                        val written = framesWritten
                        val head = minOf(headPosition(output), written)
                        val totalMs = maxOf(written * 1000L / PcmResampler.OUTPUT_SAMPLE_RATE, producedMs())
                        val level = levelAt(head, written)
                        callback(
                            head * 1000L / PcmResampler.OUTPUT_SAMPLE_RATE,
                            totalMs,
                            level,
                        )
                    } catch (_: Throwable) {
                        // AudioTrack may be released while the meter wakes up; the next loop exits.
                    }
                    try {
                        Thread.sleep(70L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }, "f300-playback-meter").apply {
                isDaemon = true
                start()
            }
        }

        /** RMS (0..1) of the last ~64 ms of audio around the playback head. */
        private fun levelAt(head: Long, total: Long): Float {
            val end = head.coerceAtMost(total)
            val start = maxOf(0L, end - 1024L)
            val count = (end - start).toInt()
            if (count < 64) return 0f
            var energy = 0.0
            for (i in 0 until count) {
                val value = ring[((start + i) and ringMask.toLong()).toInt()].toDouble()
                energy += value * value
            }
            return (kotlin.math.sqrt(energy / count) / 32768.0).toFloat().coerceIn(0f, 1f)
        }
    }

    private fun createTrack(sampleRate: Int): AudioTrack {
        val minimum = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minimum <= 0) throw IllegalStateException("音频缓冲区创建失败")
        val bufferBytes = maxOf(minimum * 4, sampleRate)
        val audioTrack = AudioTrack(
            AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .setUsage(AudioAttributes.USAGE_MEDIA).build(),
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setSampleRate(sampleRate).build(),
            bufferBytes,
            AudioTrack.MODE_STREAM,
            AudioManager.AUDIO_SESSION_ID_GENERATE,
        )
        if (audioTrack.state != AudioTrack.STATE_INITIALIZED) {
            audioTrack.release()
            throw IllegalStateException("音轨初始化失败")
        }
        return audioTrack
    }

    private fun headPosition(track: AudioTrack): Long = track.playbackHeadPosition.toLong() and 0xffffffffL

    private fun write(track: AudioTrack, samples: ShortArray, offset: Int, count: Int): Int {
        while (true) {
            val written = track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
            if (written < 0) throw IllegalStateException("音频写入失败：$written")
            if (written > 0) return written
            SystemClock.sleep(5)
        }
    }

    fun stop() {
        stopped = true
        generation++
        remote?.cancelActive()
        try {
            track?.pause()
            track?.flush()
        } catch (_: Exception) {}
    }

    fun release() {
        stop()
        executor.shutdownNow()
        // Native TTS must not be released while its generation callback is still running.
        try {
            executor.awaitTermination(3, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    companion object {
        private const val RING_FRAMES = 1 shl 15
        /**
         * Zero selects the adaptive policy. Tests may set a positive value to force a fixed
         * lookahead and compare frameworks.
         */
        @Volatile internal var INITIAL_BUFFER_MS: Long = 0L
        /** R208 experiment: let one native request stream callbacks; start on first audio chunk. */
        @Volatile internal var STREAM_WHOLE_EXPERIMENT: Boolean = false

        /** Enough lookahead to hide sentence-sized neural TTS bursts on the four-core A7. */
        internal fun targetBufferMs(text: String): Long {
            val forced = INITIAL_BUFFER_MS
            if (forced > 0L) return forced
            val segments = LanguageSegments.split(text)
            val chinese = segments.any { !it.english && it.text.any { c -> c.isLetterOrDigit() } }
            val english = segments.any { it.english && it.text.any { c -> c.isLetterOrDigit() } }
            // Matcha sentence batches arrive as one burst, so 3 s is enough to enter playback
            // safely. Piper's per-sentence VITS passes are slower than real time on the A7 and
            // arrive in discrete bursts: wait longer so its next burst is produced before the
            // initial cushion drains. Matcha/Piper hand-offs share the four cores and need the
            // largest cushion to avoid a mid-sentence gap in both sentence-level and short
            // word-level switching.
            return when {
                chinese && english -> 5_500L
                english -> 4_500L
                else -> 3_000L
            }
        }
    }
}
