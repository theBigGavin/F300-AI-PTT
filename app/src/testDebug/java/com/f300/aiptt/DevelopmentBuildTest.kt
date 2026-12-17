package com.f300.aiptt

import org.junit.Assert.assertFalse
import org.junit.Test

class DevelopmentBuildTest {
    @Test
    fun developmentBuildDoesNotForceKioskForExistingUsers() {
        assertFalse(BuildConfig.KIOSK_DEFAULT)
    }
}
