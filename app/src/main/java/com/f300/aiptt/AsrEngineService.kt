package com.f300.aiptt

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.util.Log

/** Standalone ASR host. Runs in :asr, is preloaded at boot, and serves only over local Binder. */
class AsrEngineService : Service() {
    private val lock = Any()
    @Volatile private var state = "正在启动 ASR"
    private var engine: VoiceEngine? = null
    private var session: VoiceEngine.StreamingRecognition? = null

    private val binder = object : IAsrService.Stub() {
        override fun getStatus(): String = state

        override fun reset() {
            synchronized(lock) {
                ensureEngine()
                session = engine?.newStreamingSession()
            }
        }

        override fun append(pcm16LittleEndian: ByteArray) {
            synchronized(lock) {
                ensureEngine()
                val current = session ?: engine?.newStreamingSession().also { session = it } ?: throw IllegalStateException("ASR 引擎不可用")
                val samples = ShortArray(pcm16LittleEndian.size / 2) { index ->
                    val low = pcm16LittleEndian[index * 2].toInt() and 0xff
                    val high = pcm16LittleEndian[index * 2 + 1].toInt() shl 8
                    (low or high).toShort()
                }
                current.append(samples)
            }
        }

        override fun decode(finalFlag: Boolean): String {
            synchronized(lock) {
                ensureEngine()
                val current = session ?: return ""
                return current.decode(finalFlag)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        EngineNotifications.start(this, NOTIFICATION_ID, CHANNEL_ID, "声谈 ASR 服务", "离线识别模型预热中")
        VoiceThreads.thread("f300-asr-service-load", Process.THREAD_PRIORITY_FOREGROUND) {
            try {
                synchronized(lock) { ensureEngine() }
                Log.i(TAG, "ASR service model ready")
            } catch (error: Throwable) {
                state = "ASR 加载失败：${error.message ?: error.javaClass.simpleName}"
                Log.e(TAG, "ASR service failed to load", error)
            }
        }.start()
    }

    private fun ensureEngine(): VoiceEngine {
        engine?.let { return it }
        val created = VoiceEngine(applicationContext)
        try {
            created.initializeAsr()
            state = "ready"
            engine = created
            Log.i(TAG, "ASR engine initialized")
            return created
        } catch (error: Throwable) {
            created.release()
            state = "ASR 加载失败：${error.message ?: error.javaClass.simpleName}"
            throw error
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        synchronized(lock) {
            session = null
            engine?.release()
            engine = null
            state = "ASR 服务已停止"
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "F300AsrService"
        private const val CHANNEL_ID = "asr_engine"
        private const val NOTIFICATION_ID = 3101
    }
}
