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
)

/** Serial Matcha synthesis with bounded playback buffering and deterministic interruption. */
class SpeechPlayer(
    internal val onPlaybackStarted: () -> Unit = {},
) {
    internal var onStreamChunk: ((StreamChunkTiming) -> Unit)? = null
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
        val playback = ContinuousPlayback()
        val sampleRate = client.sampleRate()
        try {
            var index = 0
            var synthesisStartedAtMs = SystemClock.elapsedRealtime()
            BoundedPipeline.run<IndexedAudio>(
                capacity = 2,
                isActive = isActive,
                consumerStarter = { task ->
                    VoiceThreads.thread("f300-audio-playback", Process.THREAD_PRIORITY_URGENT_AUDIO) { task.run() }
                },
                produce = { emit, active ->
                    client.generate(text, 1.0f, active) { samples ->
                        val synthesizedAtMs = SystemClock.elapsedRealtime()
                        emit(IndexedAudio(index++, PreparedAudio(
                            PcmPlayback.prepare(samples, sampleRate),
                            sampleRate,
                            text,
                            synthesisStartedAtMs,
                            synthesizedAtMs,
                        )))
                        synthesisStartedAtMs = SystemClock.elapsedRealtime()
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
    private inner class ContinuousPlayback {
        private var audioTrack: AudioTrack? = null
        private var started = false
        private var framesWritten = 0L

        fun write(indexed: IndexedAudio, isActive: () -> Boolean) {
            val audio = indexed.audio
            if (audio.samples.isEmpty()) return
            if (!isActive()) throw PlaybackCancelled()
            val samples = PcmResampler.to16k(audio.samples, audio.sampleRate)
            val output = audioTrack ?: createTrack(PcmResampler.OUTPUT_SAMPLE_RATE).also {
                audioTrack = it
                track = it
            }
            val hadStarted = started
            val bufferedBefore = if (hadStarted) framesWritten - headPosition(output) else 0L
            val writeStartedAtMs = SystemClock.elapsedRealtime()
            var offset = 0
            if (!started) {
                val initial = minOf(samples.size, PcmResampler.OUTPUT_SAMPLE_RATE / 4)
                offset += write(output, samples, 0, initial)
                output.play()
                started = true
                onPlaybackStarted()
            }
            while (isActive() && offset < samples.size) {
                val count = minOf(4096, samples.size - offset)
                offset += write(output, samples, offset, count)
            }
            if (!isActive()) throw PlaybackCancelled()
            framesWritten += samples.size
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
                try { output.release() } catch (_: Exception) {}
                if (track === output) track = null
                audioTrack = null
            }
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
}
