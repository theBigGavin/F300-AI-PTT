package com.f300.aiptt

import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import android.view.View
import android.view.WindowManager

/** Reversible Device Owner lock task; ADB/root access and user accounts are never changed. */
internal object KioskController {
    fun enter(activity: Activity) {
        val owner = isDeviceOwner(activity)
        if (owner) {
            val policy = policy(activity)
            policy.setLockTaskPackages(
                admin(activity),
                KioskLockPlan.allowedPackages(activity.packageName),
            )
            // API 21+ Device Owner policy blocks expansion, not just the window's immersive flags.
            policy.setStatusBarDisabled(admin(activity), true)
            // Dedicated devices must boot straight into ShengTan even if the ROM drops BOOT_COMPLETED.
            try {
                val home = IntentFilter(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addCategory(Intent.CATEGORY_DEFAULT)
                }
                policy.addPersistentPreferredActivity(
                    admin(activity),
                    home,
                    ComponentName(activity.packageName, MainActivity::class.java.name),
                )
            } catch (error: Exception) {
                Log.w(TAG, "Unable to register ShengTan as persistent Home", error)
            }
        }

        val manager = activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val currentMode = manager.lockTaskModeState
        if (currentMode == ActivityManager.LOCK_TASK_MODE_PINNED && owner) {
            // Replace an old user-approved pinning session with managed lock task.
            try { activity.stopLockTask() } catch (error: Exception) {
                Log.w(TAG, "Unable to replace legacy screen pinning", error)
            }
        }
        if (KioskLockPlan.shouldStart(currentMode, owner)) activity.startLockTask()

        // Lock-task transitions may restore system UI. Reapply after the new window settles.
        applySystemUi(activity, true)
        activity.window.decorView.post {
            if (!activity.isDestroyed && AppPreferences.kioskEnabled(activity)) {
                applySystemUi(activity, true)
            }
        }
    }

    fun exit(activity: Activity) {
        val manager = activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        if (KioskLockPlan.shouldStop(manager.lockTaskModeState)) {
            try { activity.stopLockTask() } catch (error: Exception) {
                Log.w(TAG, "Unable to stop lock task", error)
            }
        }
        if (isDeviceOwner(activity)) {
            val policy = policy(activity)
            try { policy.setStatusBarDisabled(admin(activity), false) } catch (error: Exception) {
                Log.w(TAG, "Unable to restore status bar", error)
            }
            try { policy.setLockTaskPackages(admin(activity), emptyArray()) } catch (error: Exception) {
                Log.w(TAG, "Unable to clear lock-task whitelist", error)
            }
            try { policy.clearPackagePersistentPreferredActivities(admin(activity), activity.packageName) } catch (error: Exception) {
                Log.w(TAG, "Unable to restore system Home", error)
            }
        }
        applySystemUi(activity, false)
    }

    fun applySystemUi(activity: Activity, enabled: Boolean) {
        if (enabled) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            activity.window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            activity.window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        }
    }

    /** Reflect real system state; a saved preference alone never counts as an active kiosk. */
    fun isActive(activity: Activity): Boolean = AppPreferences.kioskEnabled(activity) && isLocked(activity)

    fun isLocked(activity: Activity): Boolean {
        val manager = activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return manager.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
    }

    fun isDeviceOwner(context: Context): Boolean = policy(context).isDeviceOwnerApp(context.packageName)

    /**
     * The managed kiosk allows the trusted system PackageInstaller so a verified in-app update
     * can be confirmed. Android 7 stores the unknown-source switch as a secure setting.
     */
    fun allowSystemInstaller(context: Context) {
        if (!isDeviceOwner(context)) return
        try {
            @Suppress("DEPRECATION")
            policy(context).setSecureSetting(admin(context), "install_non_market_apps", "1")
        } catch (error: Exception) {
            Log.w(TAG, "Unable to enable the system installer for self-update", error)
        }
    }

    private fun policy(context: Context): DevicePolicyManager =
        context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

    fun admin(context: Context): ComponentName = ComponentName(context, KioskDeviceAdminReceiver::class.java)

    private const val TAG = "F300Kiosk"
}
