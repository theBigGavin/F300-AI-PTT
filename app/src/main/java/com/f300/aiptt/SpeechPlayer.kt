package com.f300.aiptt

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import java.util.concurrent.Executors

class SpeechPlayer {
    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var stopped = true
    @Volatile private var track: AudioTrack? = null
    private var generation = 0

    fun speak(tts: OfflineTts, text: String, onFinished: (Boolean) -> Unit, onError: (String) -> Unit) {
        stop()
        stopped = false
        val ticket = ++generation
        executor.execute {
            var audioTrack: AudioTrack? = null
            try {
                val sampleRate = tts.sampleRate()
                val minimum = AudioTrack.getMinBufferSize(
                    sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT
                )
                audioTrack = AudioTrack(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setUsage(AudioAttributes.USAGE_MEDIA).build(),
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setSampleRate(sampleRate).build(),
                    (minimum * 2).coerceAtLeast(4096),
                    AudioTrack.MODE_STREAM,
                    AudioManager.AUDIO_SESSION_ID_GENERATE
                )
                track = audioTrack
                audioTrack.play()
                tts.generateWithConfigAndCallback(
                    text,
                    GenerationConfig(sid = 10, speed = 1.0f)
                ) { samples ->
                    if (stopped || ticket != generation) {
                        0
                    } else {
                        audioTrack.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
                        1
                    }
                }
                val completed = !stopped && ticket == generation
                if (completed) {
                    audioTrack.stop()
                }
                onFinished(completed)
            } catch (error: Exception) {
                if (!stopped) onError(error.message ?: "离线播报失败")
            } finally {
                try { audioTrack?.release() } catch (_: Exception) {}
                if (track === audioTrack) track = null
            }
        }
    }

    fun stop() {
        stopped = true
        generation++
        try {
            track?.pause()
            track?.flush()
        } catch (_: Exception) {}
    }

    fun release() {
        stop()
        executor.shutdownNow()
    }
}
