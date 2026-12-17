package com.f300.aiptt

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.k2fsa.sherpa.onnx.WaveData
import com.k2fsa.sherpa.onnx.WaveReader
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Android/Pico English synthesis to WAV; all synthesis remains on the device. */
class SystemEnglishTts(context: Context) : AutoCloseable {
    private val applicationContext = context.applicationContext
    private val initialized = CountDownLatch(1)
    private val initStatus = AtomicReference(Int.MIN_VALUE)
    private val engine = TextToSpeech(applicationContext) { status ->
        initStatus.set(status)
        initialized.countDown()
    }

    @Volatile var current: TextToSpeech? = null
        private set

    init {
        if (!initialized.await(15, TimeUnit.SECONDS) || initStatus.get() != TextToSpeech.SUCCESS) {
            engine.shutdown()
            throw IllegalStateException("系统英文语音引擎初始化失败")
        }
        if (engine.isLanguageAvailable(Locale.ENGLISH) < TextToSpeech.LANG_AVAILABLE ||
            engine.setLanguage(Locale.US) < TextToSpeech.LANG_AVAILABLE) {
            engine.shutdown()
            throw IllegalStateException("设备缺少离线英文语音数据")
        }
        current = engine
    }

    fun synthesize(text: String, file: File, isActive: () -> Boolean): WaveData {
        if (!isActive()) throw PlaybackCancelled()
        file.delete()
        val finished = CountDownLatch(1)
        val failed = AtomicReference(false)
        val utteranceId = "f300-${System.nanoTime()}"
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) {
                if (id == utteranceId) finished.countDown()
            }
            @Deprecated("Required by Android API 24")
            override fun onError(id: String?) {
                if (id == utteranceId) {
                    failed.set(true)
                    finished.countDown()
                }
            }
        })
        if (engine.synthesizeToFile(text, Bundle(), file, utteranceId) != TextToSpeech.SUCCESS) {
            throw IllegalStateException("英文语音合成失败")
        }
        while (isActive()) {
            if (finished.await(100, TimeUnit.MILLISECONDS)) break
        }
        if (!isActive()) {
            engine.stop()
            throw PlaybackCancelled()
        }
        if (failed.get()) throw IllegalStateException("英文语音合成失败")
        try {
            return WaveReader.readWave(file.absolutePath)
        } finally {
            file.delete()
        }
    }

    override fun close() {
        current = null
        engine.stop()
        engine.shutdown()
    }
}
