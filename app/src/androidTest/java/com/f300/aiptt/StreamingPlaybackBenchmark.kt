package com.f300.aiptt

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/** Native-rate, single-AudioTrack playback measurement shared by all TTS candidates. */
internal object StreamingPlaybackBenchmark {
    private const val FIXED_GAIN = 0.7f

    fun measureStreaming(tts: OfflineTts, text: String, config: GenerationConfig): JSONObject {
        val startedAt = SystemClock.elapsedRealtime()
        val synthesisFinishedMs = AtomicLong(-1)
        val player = Player(tts.sampleRate(), startedAt)
        var completed = false
        try {
            BoundedPipeline.run<AudioChunk>(
                capacity = 2,
                consumerStarter = { task ->
                    VoiceThreads.thread("tts-benchmark-playback", Process.THREAD_PRIORITY_URGENT_AUDIO) {
                        task.run()
                    }
                },
                produce = { emit, active ->
                    tts.generateWithConfigAndCallback(text, config) { samples ->
                        if (!active()) {
                            0
                        } else {
                            if (samples.isNotEmpty()) {
                                emit(AudioChunk(samples.copyOf(), SystemClock.elapsedRealtime()))
                            }
                            1
                        }
                    }
                    synthesisFinishedMs.set(SystemClock.elapsedRealtime() - startedAt)
                },
                consume = { chunk, _ -> player.write(chunk) },
            )
            completed = true
        } finally {
            player.close(drain = completed)
        }
        return player.report(text)
            .put("streaming", true)
            .put("synthesisFinishedMs", synthesisFinishedMs.get())
    }

    fun measureCompleted(samples: FloatArray, sampleRate: Int, text: String): JSONObject {
        val startedAt = SystemClock.elapsedRealtime()
        val player = Player(sampleRate, startedAt)
        var completed = false
        try {
            player.write(AudioChunk(samples, startedAt))
            completed = true
        } finally {
            player.close(drain = completed)
        }
        return player.report(text)
            .put("streaming", false)
            .put("synthesisFinishedMs", 0)
    }

    private data class AudioChunk(val samples: FloatArray, val arrivedAtMs: Long)

    private class Player(private val sampleRate: Int, private val startedAt: Long) {
        private var track: AudioTrack? = null
        private var started = false
        private var framesWritten = 0L
        private var firstAudioMs = -1L
        private var underrunCount = 0
        private val chunks = JSONArray()

        fun write(chunk: AudioChunk) {
            if (chunk.samples.isEmpty()) return
            val pcm = ShortArray(chunk.samples.size) { index ->
                val sample = if (chunk.samples[index].isFinite()) chunk.samples[index] else 0f
                (sample.coerceIn(-1f, 1f) * FIXED_GAIN * 32767f).roundToInt().toShort()
            }
            val output = track ?: createTrack(sampleRate).also { track = it }
            val bufferedBefore = if (started) framesWritten - headPosition(output) else 0L
            val starved = started && bufferedBefore <= 0
            if (starved) underrunCount++
            val writeStartedAt = SystemClock.elapsedRealtime()
            var offset = 0
            if (!started) {
                val initial = minOf(pcm.size, sampleRate / 10)
                offset += writeAll(output, pcm, 0, initial)
                output.play()
                started = true
                firstAudioMs = SystemClock.elapsedRealtime() - startedAt
            }
            while (offset < pcm.size) {
                val count = minOf(4096, pcm.size - offset)
                offset += writeAll(output, pcm, offset, count)
            }
            framesWritten += pcm.size
            chunks.put(JSONObject()
                .put("arrivedMs", chunk.arrivedAtMs - startedAt)
                .put("audioDurationMs", pcm.size * 1000L / sampleRate)
                .put("writeStartedMs", writeStartedAt - startedAt)
                .put("writesFinishedMs", SystemClock.elapsedRealtime() - startedAt)
                .put("bufferedMsBeforeWrite", bufferedBefore * 1000L / sampleRate)
                .put("starvedBeforeWrite", starved))
        }

        fun close(drain: Boolean) {
            val output = track ?: return
            try {
                if (drain && started) {
                    val deadline = SystemClock.elapsedRealtime() + framesWritten * 1000L / sampleRate + 2_000L
                    while (headPosition(output) < framesWritten && SystemClock.elapsedRealtime() < deadline) {
                        SystemClock.sleep(20)
                    }
                    output.stop()
                }
            } finally {
                try { output.release() } catch (_: Exception) {}
                track = null
            }
        }

        fun report(text: String): JSONObject = JSONObject()
            .put("text", text)
            .put("sampleRate", sampleRate)
            .put("nativeSampleRate", true)
            .put("fixedGain", FIXED_GAIN.toDouble())
            .put("firstAudioMs", firstAudioMs)
            .put("totalMs", SystemClock.elapsedRealtime() - startedAt)
            .put("audioDurationMs", framesWritten * 1000L / sampleRate)
            .put("underrunCount", underrunCount)
            .put("chunks", chunks)

        private fun createTrack(sampleRate: Int): AudioTrack {
            val minimum = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minimum <= 0) throw IllegalStateException("音频缓冲区创建失败")
            val output = AudioTrack(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build(),
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setSampleRate(sampleRate)
                    .build(),
                maxOf(minimum * 4, sampleRate),
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE,
            )
            if (output.state != AudioTrack.STATE_INITIALIZED) {
                output.release()
                throw IllegalStateException("音轨初始化失败")
            }
            return output
        }

        private fun headPosition(output: AudioTrack): Long =
            output.playbackHeadPosition.toLong() and 0xffffffffL

        private fun writeAll(output: AudioTrack, samples: ShortArray, offset: Int, count: Int): Int {
            while (true) {
                val written = output.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
                if (written < 0) throw IllegalStateException("音频写入失败：$written")
                if (written > 0) return written
                SystemClock.sleep(5)
            }
        }
    }
}
