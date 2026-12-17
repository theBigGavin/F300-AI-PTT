package com.f300.aiptt

import android.app.ActivityManager
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KioskLockPlanTest {
    @Test
    fun ownerWhitelistContainsOnlyShengTanSettingsAndTrustedPackageInstaller() {
        assertArrayEquals(
            arrayOf("com.f300.aiptt", "com.android.settings", "com.android.packageinstaller"),
            KioskLockPlan.allowedPackages("com.f300.aiptt"),
        )
    }

    @Test
    fun everyUnlockedActivityCanStartLockTask() {
        assertTrue(KioskLockPlan.shouldStart(ActivityManager.LOCK_TASK_MODE_NONE, false))
        assertTrue(KioskLockPlan.shouldStart(ActivityManager.LOCK_TASK_MODE_NONE, true))
    }

    @Test
    fun ownerUpgradesPinningWithoutRestartingManagedLock() {
        assertTrue(KioskLockPlan.shouldStart(ActivityManager.LOCK_TASK_MODE_PINNED, true))
        assertFalse(KioskLockPlan.shouldStart(ActivityManager.LOCK_TASK_MODE_PINNED, false))
        assertFalse(KioskLockPlan.shouldStart(ActivityManager.LOCK_TASK_MODE_LOCKED, true))
    }

    @Test
    fun exitStopsBothPinnedAndManagedModes() {
        assertFalse(KioskLockPlan.shouldStop(ActivityManager.LOCK_TASK_MODE_NONE))
        assertTrue(KioskLockPlan.shouldStop(ActivityManager.LOCK_TASK_MODE_PINNED))
        assertTrue(KioskLockPlan.shouldStop(ActivityManager.LOCK_TASK_MODE_LOCKED))
    }
}
