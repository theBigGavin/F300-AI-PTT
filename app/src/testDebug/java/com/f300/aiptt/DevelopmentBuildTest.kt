package com.f300.aiptt

import org.junit.Assert.assertTrue
import org.junit.Test

class DevelopmentBuildTest {
    @Test
    fun unifiedTestBuildDefaultsToKiosk() {
        assertTrue(BuildConfig.KIOSK_DEFAULT)
    }
}
