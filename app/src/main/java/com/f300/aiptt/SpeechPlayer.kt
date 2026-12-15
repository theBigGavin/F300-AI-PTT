package com.f300.aiptt

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import java.io.File
import java.util.concurrent.TimeUnit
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
)

class SpeechPlayer(
    internal val onPlaybackStarted: () -> Unit = {},
) {
    internal var onStreamChunk: ((StreamChunkTiming) -> Unit)? = null
    private val executor = VoiceThreads.single("f300-speech-synthesis", Process.THREAD_PRIORITY_FOREGROUND)
    @Volatile private var stopped = true
    @Volatile private var track: AudioTrack? = null
    @Volatile private var englishTts: SystemEnglishTts? = null
    private var generation = 0
    private val fileSequence = AtomicLong(0)

    private data class PreparedAudio(
        val samples: ShortArray,
        val sampleRate: Int,
        val text: String = "",
        val synthesisStartedAtMs: Long = SystemClock.elapsedRealtime(),
        val synthesizedAtMs: Long = SystemClock.elapsedRealtime(),
    )

    private data class IndexedAudio(val index: Int, val audio: PreparedAudio)

    /** Compatibility entry for Chinese-only tests and callers. */
    fun speak(tts: OfflineTts, text: String, onFinished: (Boolean) -> Unit, onError: (String) -> Unit) {
        submit(onFinished, onError) { isActive -> playChinese(tts, text, isActive) }
    }

    fun speakMixed(
        context: Context,
        tts: OfflineTts,
        text: String,
        onFinished: (Boolean) -> Unit,
        onError: (String) -> Unit,
    ) {
        val applicationContext = context.applicationContext
        submit(onFinished, onError) { isActive ->
            val segments = SpeechText.splitForPlayback(text)
            var english: SystemEnglishTts? = null
            val playback = ContinuousPlayback()
            try {
                val hasChinese = segments.any { it.language == SpeechText.Language.CHINESE }
                val hasEnglish = segments.any { it.language == SpeechText.Language.ENGLISH }
                BoundedPipeline.run<IndexedAudio>(
                    capacity = 2,
                    // A short Chinese lead-in must not finish before the system English engine
                    // has produced its first chunk. Pure Chinese starts on its first native chunk.
                    preloadItems = if (hasChinese && hasEnglish) 2 else 0,
                    isActive = isActive,
                    consumerStarter = { task ->
                        VoiceThreads.thread("f300-audio-playback", Process.THREAD_PRIORITY_URGENT_AUDIO) {
                            task.run()
                        }
                    },
                    produce = { emit, active ->
                        for ((index, segment) in segments.withIndex()) {
                            if (!active()) throw PlaybackCancelled()
                            val synthesisStartedAtMs = SystemClock.elapsedRealtime()
                            if (segment.language == SpeechText.Language.ENGLISH) {
                                if (english == null) {
                                    english = SystemEnglishTts(applicationContext).also { englishTts = it }
                                }
                                val output = File(
                                    applicationContext.cacheDir,
                                    "speech-${fileSequence.incrementAndGet()}.wav"
                                )
                                val wave = english!!.synthesize(segment.text, output, active)
                                val audio = PreparedAudio(
                                    PcmPlayback.prepare(wave.samples, wave.sampleRate),
                                    wave.sampleRate,
                                    segment.text,
                                    synthesisStartedAtMs,
                                    SystemClock.elapsedRealtime(),
                                )
                                emit(IndexedAudio(index, audio))
                            } else {
                                generateChinese(tts, segment.text, active) { samples ->
                                    val audio = PreparedAudio(
                                        PcmPlayback.prepare(samples, tts.sampleRate()),
                                        tts.sampleRate(),
                                        segment.text,
                                        synthesisStartedAtMs,
                                        SystemClock.elapsedRealtime(),
                                    )
                                    emit(IndexedAudio(index, audio))
                                }
                            }
                        }
                    },
                    consume = { indexed, active ->
                        playback.write(indexed, active)
                    }
                )
            } finally {
                try {
                    playback.close(isActive())
                } finally {
                    english?.close()
                    if (englishTts === english) englishTts = null
                }
            }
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

    private fun playChinese(tts: OfflineTts, text: String, isActive: () -> Boolean) {
        val audio = synthesizeChinese(tts, text, isActive)
        val playback = ContinuousPlayback()
        try {
            playback.write(IndexedAudio(0, audio), isActive)
        } finally {
            playback.close(isActive())
        }
    }

    private fun synthesizeChinese(tts: OfflineTts, text: String, isActive: () -> Boolean): PreparedAudio {
        val chunks = mutableListOf<FloatArray>()
        var total = 0
        generateChinese(tts, text, isActive) { samples ->
            chunks.add(samples)
            total += samples.size
        }
        val audio = FloatArray(total)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(audio, offset)
            offset += chunk.size
        }
        return PreparedAudio(PcmPlayback.prepare(audio, tts.sampleRate()), tts.sampleRate())
    }

    /** Emits native synthesis callbacks immediately; backpressure bounds queued PCM retention. */
    private fun generateChinese(
        tts: OfflineTts,
        text: String,
        isActive: () -> Boolean,
        onChunk: (FloatArray) -> Unit,
    ) {
        val startedAt = SystemClock.elapsedRealtime()
        var total = 0
        var chunkCount = 0
        var callbackFailure: Throwable? = null
        tts.generateWithConfigAndCallback(text, GenerationConfig(sid = 10, speed = 1.0f)) { samples ->
            if (!isActive() || callbackFailure != null) {
                0
            } else {
                try {
                    val copy = samples.copyOf()
                    onChunk(copy)
                    total += copy.size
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
            "Chinese synthesized in ${SystemClock.elapsedRealtime() - startedAt} ms, " +
                "chunks=$chunkCount samples=$total"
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
            val bufferedBefore = if (started) framesWritten - headPosition(output) else 0L
            val writeStartedAtMs = SystemClock.elapsedRealtime()
            var offset = 0
            if (!started) {
                // Prime once per reply, not once per native callback.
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
                starvedBeforeWrite = started && bufferedBefore <= 0 && framesWritten > samples.size,
            ))
        }

        fun close(isActive: Boolean) {
            val output = audioTrack ?: return
            try {
                if (isActive && started) {
                    // Drain only the final tail. Short callback chunks never pay a timeout.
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
        // At least 500 ms or four HAL buffers, so brief UI/CPU scheduling cannot starve audio.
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
            AudioManager.AUDIO_SESSION_ID_GENERATE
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
        try {
            track?.pause()
            track?.flush()
        } catch (_: Exception) {}
        try { englishTts?.current?.stop() } catch (_: Exception) {}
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
