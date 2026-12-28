package com.f300.aiptt

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * Keeps the kiosk's voice host process resident and restores its only Home activity.
 * Audio models remain owned by the existing voice pipeline; this service adds no second engine.
 */
class VoiceResidentService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var foreground = false
    private val officialObserver by lazy { DshOfficialObserver(applicationContext) }
    private val recoverUi = Runnable {
        if (AppPreferences.kioskEnabled(this) && !mainActivityAlive) openMainActivity()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!AppPreferences.kioskEnabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        showForeground()
        when (intent?.action) {
            ACTION_BOOT -> scheduleUiRecovery(BOOT_RECOVERY_DELAY_MS)
            ACTION_RECOVER -> scheduleUiRecovery(RECOVERY_DELAY_MS)
            ACTION_OFFICIAL_SYNC -> { officialObserver.start(); officialObserver.refresh() }
            ACTION_START -> Unit
            null -> scheduleUiRecovery(RECOVERY_DELAY_MS)
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (AppPreferences.kioskEnabled(this)) {
            scheduleServiceRestart(applicationContext)
        } else {
            stopSelf()
        }
    }

    override fun onDestroy() {
        officialObserver.stop()
        handler.removeCallbacksAndMessages(null)
        val shouldRecover = AppPreferences.kioskEnabled(this)
        if (shouldRecover) scheduleServiceRestart(applicationContext)
        if (foreground) stopForeground(true)
        foreground = false
        super.onDestroy()
    }

    private fun showForeground() {
        if (foreground) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "声谈语音服务",
                NotificationManager.IMPORTANCE_MIN,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        val notification = builder
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("声谈语音服务")
            .setContentText("离线语音正在后台保持运行")
            .setContentIntent(openApp)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setPriority(Notification.PRIORITY_MIN)
            .build()
        startForeground(NOTIFICATION_ID, notification)
        foreground = true
    }

    private fun scheduleUiRecovery(delayMs: Long) {
        handler.removeCallbacks(recoverUi)
        handler.postDelayed(recoverUi, delayMs)
    }

    private fun openMainActivity() {
        try {
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        } catch (error: Throwable) {
            Log.e(TAG, "Unable to restore ShengTan Home", error)
            scheduleServiceRestart(applicationContext)
        }
    }

    companion object {
        private const val TAG = "F300Resident"
        private const val CHANNEL_ID = "offline_voice"
        private const val NOTIFICATION_ID = 3001
        private const val RECOVERY_REQUEST_CODE = 3002
        private const val ACTION_START = "com.f300.aiptt.action.START"
        private const val ACTION_BOOT = "com.f300.aiptt.action.BOOT"
        private const val ACTION_RECOVER = "com.f300.aiptt.action.RECOVER"
        private const val ACTION_OFFICIAL_SYNC = "com.f300.aiptt.action.OFFICIAL_SYNC"
        private const val RECOVERY_DELAY_MS = 600L
        private const val BOOT_RECOVERY_DELAY_MS = 1_500L

        @Volatile internal var mainActivityAlive = false

        fun sync(context: Context) {
            AppPreferences.provisionDedicatedKiosk(context)
            val intent = Intent(context, VoiceResidentService::class.java)
            if (AppPreferences.kioskEnabled(context)) {
                intent.action = ACTION_START
                context.startService(intent)
            } else {
                context.stopService(intent)
            }
        }

        fun recover(context: Context) {
            if (!AppPreferences.kioskEnabled(context)) return
            context.startService(Intent(context, VoiceResidentService::class.java).setAction(ACTION_RECOVER))
        }

        /** R196: MainActivity asks the already-resident kiosk service to attach the display-only
         * official observer for the currently selected session. No speech is initiated here. */
        fun refreshOfficialSync(context: Context) {
            if (!AppPreferences.kioskEnabled(context)) return
            try { context.startService(Intent(context, VoiceResidentService::class.java).setAction(ACTION_OFFICIAL_SYNC)) } catch (_: Throwable) {}
        }

        fun startAfterBoot(context: Context) {
            if (!AppPreferences.kioskEnabled(context)) return
            context.startService(Intent(context, VoiceResidentService::class.java).setAction(ACTION_BOOT))
        }

        private fun scheduleServiceRestart(context: Context) {
            if (!AppPreferences.kioskEnabled(context)) return
            val intent = Intent(context, VoiceResidentService::class.java).setAction(ACTION_RECOVER)
            val pending = PendingIntent.getService(
                context,
                RECOVERY_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarm.setExact(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + RECOVERY_DELAY_MS,
                pending,
            )
        }
    }
}
