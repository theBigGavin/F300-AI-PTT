package com.f300.aiptt

import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.util.Log
import java.io.File
import java.io.FileInputStream

internal data class SilentInstallStart(val started: Boolean, val reason: String = "")

/**
 * Device Owner silent update path: installs a verified update APK through a PackageInstaller
 * session instead of launching the system PackageInstallerActivity. On DOSMONO/HYST firmware the
 * activity is gated by a vendor install whitelist, while the Device Owner session commit is
 * processed directly by the system and bypasses that UI. Non-Device-Owner builds fall back to the
 * existing ACTION_VIEW installer flow. When the Device Owner path refuses a package before a
 * session exists (e.g. signer mismatch), TeSettingsActivity surfaces the refusal reason instead of
 * falling back to the vendor-gated system installer.
 */
internal object DeviceOwnerInstaller {
    private const val TAG = "F300Ota"
    private const val WRITE_CHUNK = 64 * 1024

    fun isDeviceOwner(context: Context): Boolean {
        return try {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            dpm?.isDeviceOwnerApp(context.packageName) == true
        } catch (_: Throwable) {
            false
        }
    }

    fun start(context: Context, apk: File, versionName: String, versionCode: Int): SilentInstallStart {
        if (!isDeviceOwner(context)) return SilentInstallStart(false, "not_device_owner")
        if (!apk.isFile || apk.length() <= 0L) return SilentInstallStart(false, "更新包不存在或为空")
        if (!signedLikeCurrentApp(context, apk)) {
            Log.w(TAG, "silent install refused: update APK signer does not match installed app")
            return SilentInstallStart(false, "更新包签名与当前应用不一致")
        }
        var sessionId = -1
        var committed = false
        try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                setSize(apk.length())
            }
            sessionId = installer.createSession(params)
            Log.i(TAG, "silent session created id=$sessionId apkBytes=${apk.length()} target=$versionName/$versionCode deviceOwner=true")
            installer.openSession(sessionId).use { session ->
                FileInputStream(apk).use { input ->
                    session.openWrite("base.apk", 0L, apk.length()).use { output ->
                        val buffer = ByteArray(WRITE_CHUNK)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                        session.fsync(output)
                    }
                }
                val resultIntent = Intent(context, UpdateInstallReceiver::class.java).apply {
                    action = UpdateInstallReceiver.ACTION_INSTALL_RESULT
                    putExtra(UpdateInstallReceiver.EXTRA_VERSION_NAME, versionName)
                    putExtra(UpdateInstallReceiver.EXTRA_VERSION_CODE, versionCode)
                }
                val pending = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    resultIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT,
                )
                session.commit(pending.intentSender)
                committed = true
            }
            Log.i(TAG, "silent session committed id=$sessionId")
            return SilentInstallStart(true)
        } catch (error: Throwable) {
            Log.w(TAG, "silent install could not start: ${error.javaClass.simpleName}: ${error.message}")
            if (sessionId >= 0 && !committed) {
                try {
                    context.packageManager.packageInstaller.abandonSession(sessionId)
                } catch (_: Throwable) {
                }
            }
            return SilentInstallStart(false, error.message?.take(160) ?: error.javaClass.simpleName)
        }
    }

    /** Defense in depth on top of the signed manifest SHA-256: the APK must carry the installed app's signer. */
    private fun signedLikeCurrentApp(context: Context, apk: File): Boolean {
        return try {
            val pm = context.packageManager
            @Suppress("DEPRECATION")
            val current = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures.orEmpty()
            @Suppress("DEPRECATION")
            val archive = pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNATURES)?.signatures.orEmpty()
            if (current.isEmpty() || archive.isEmpty()) return false
            archive.any { candidate -> current.any { it.toByteArray().contentEquals(candidate.toByteArray()) } }
        } catch (_: Throwable) {
            false
        }
    }
}
