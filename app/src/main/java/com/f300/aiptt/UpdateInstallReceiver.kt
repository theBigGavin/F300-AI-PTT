package com.f300.aiptt

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log

/** Receives the PackageInstaller session result for the Device Owner silent update path. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_RESULT) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val versionName = intent.getStringExtra(EXTRA_VERSION_NAME).orEmpty()
        val versionCode = intent.getIntExtra(EXTRA_VERSION_CODE, -1)
        UpdateInstallResultStore.save(context, status, message, versionName, versionCode)
        Log.i(TAG, "session result status=$status phase=${UpdateInstallResult.phaseFor(status)} message=${message.take(180)}")
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "com.f300.aiptt.action.UPDATE_INSTALL_RESULT"
        const val EXTRA_VERSION_NAME = "f300.update.version_name"
        const val EXTRA_VERSION_CODE = "f300.update.version_code"
        private const val TAG = "F300Ota"
    }
}
