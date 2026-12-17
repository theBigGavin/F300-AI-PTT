package com.f300.aiptt

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts only dedicated/enabled kiosk installations; development builds stay unchanged. */
class KioskBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        AppPreferences.provisionDedicatedKiosk(context)
        EngineLauncher.startAll(context)
        if (AppPreferences.kioskEnabled(context)) VoiceResidentService.startAfterBoot(context)
    }
}
