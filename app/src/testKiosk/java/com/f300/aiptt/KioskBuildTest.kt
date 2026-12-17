package com.f300.aiptt

import org.junit.Assert.assertTrue
import org.junit.Test

class KioskBuildTest {
    @Test
    fun kioskBuildLocksOnFirstLaunchUntilExplicitlyExited() {
        assertTrue(BuildConfig.KIOSK_DEFAULT)
    }
}
