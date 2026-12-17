package com.f300.aiptt

import android.app.ActivityManager

/** Pure lock-task decisions shared by activities and verified without a device. */
internal object KioskLockPlan {
    const val SETTINGS_PACKAGE = "com.android.settings"
    const val PACKAGE_INSTALLER = "com.android.packageinstaller"

    fun allowedPackages(applicationPackage: String): Array<String> =
        arrayOf(applicationPackage, SETTINGS_PACKAGE, PACKAGE_INSTALLER)

    fun shouldStart(currentMode: Int, deviceOwner: Boolean): Boolean = when (currentMode) {
        ActivityManager.LOCK_TASK_MODE_NONE -> true
        // A Device Owner can replace legacy screen pinning with managed lock task without a prompt.
        ActivityManager.LOCK_TASK_MODE_PINNED -> deviceOwner
        else -> false
    }

    fun shouldStop(currentMode: Int): Boolean = currentMode != ActivityManager.LOCK_TASK_MODE_NONE
}
