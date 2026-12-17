package com.f300.aiptt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectBootSplashTest {
    @Test
    fun dedicatedHomeWaitsOnlyWhileCredentialStorageIsLocked() {
        assertTrue(DirectBootSplash.shouldWaitForUnlock(kioskBuild = true, userUnlocked = false))
        assertFalse(DirectBootSplash.shouldWaitForUnlock(kioskBuild = true, userUnlocked = true))
    }

    @Test
    fun developmentBuildKeepsItsExistingStartupFlow() {
        assertFalse(DirectBootSplash.shouldWaitForUnlock(kioskBuild = false, userUnlocked = false))
        assertFalse(DirectBootSplash.shouldWaitForUnlock(kioskBuild = false, userUnlocked = true))
    }
}
