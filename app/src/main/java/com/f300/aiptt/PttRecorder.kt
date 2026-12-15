package com.f300.aiptt

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class PttRecorder {
    private var audioRecord: AudioRecord? = null
    private var worker: Thread? = null
    private val running = AtomicBoolean(false)
    @Volatile private var lastAudio: ByteArray = ByteArray(0)

    fun start(onError: (String) -> Unit, onChunk: (ShortArray, Float) -> Unit = { _, _ -> }): Boolean {
        if (running.get()) return false
        val minimum = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minimum <= 0) {
            onError("设备不支持 16 kHz 单声道录音")
            return false
        }
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            (minimum * 2).coerceAtLeast(4096)
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            onError("麦克风初始化失败")
            return false
        }
        audioRecord = record
        running.set(true)
        try {
            record.startRecording()
        } catch (error: Exception) {
            running.set(false)
            record.release()
            audioRecord = null
            onError(error.message ?: "麦克风启动失败")
            return false
        }
        lastAudio = ByteArray(0)
        worker = VoiceThreads.thread("f300-audio-recorder", Process.THREAD_PRIORITY_URGENT_AUDIO) {
            val output = ByteArrayOutputStream(SAMPLE_RATE * 2 * 12)
            val buffer = ShortArray(1024)
            try {
                while (running.get()) {
                    val count = record.read(buffer, 0, buffer.size)
                    if (count > 0) {
                        var energy = 0.0
                        for (index in 0 until count) {
                            val value = buffer[index].toInt()
                            energy += value.toDouble() * value.toDouble()
                            output.write(value and 0xff)
                            output.write((value shr 8) and 0xff)
                        }
                        val level = (sqrt(energy / count) / 32768.0).toFloat()
                        onChunk(buffer.copyOf(count), level)
                        if (output.size() >= MAX_BYTES) break
                    } else if (count < 0 && running.get()) {
                        throw IllegalStateException("录音读取错误：$count")
                    }
                }
            } catch (error: Exception) {
                if (running.get()) onError(error.message ?: "录音失败")
            } finally {
                running.set(false)
                try { record.stop() } catch (_: Exception) {}
                record.release()
                if (audioRecord === record) audioRecord = null
                lastAudio = output.toByteArray()
            }
        }
        worker?.start()
        return true
    }

    fun stop(): ShortArray {
        running.set(false)
        try { audioRecord?.stop() } catch (_: Exception) {}
        worker?.join(1500)
        worker = null
        val bytes = lastAudio
        lastAudio = ByteArray(0)
        return Pcm16.fromLittleEndian(bytes)
    }

    fun isRecording(): Boolean = running.get()

    companion object {
        const val SAMPLE_RATE = 16000
        private const val MAX_SECONDS = 60
        private const val MAX_BYTES = SAMPLE_RATE * 2 * MAX_SECONDS
    }
}
