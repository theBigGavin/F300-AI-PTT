package com.f300.aiptt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OtaInstallGuidanceTest {
    @Test
    fun genericDeviceGetsCurrentBuildAndRetryGuidanceWithoutVendorHints() {
        val message = OtaInstallGuidance.incompleteMessage("0.4.0", 34, "Google", "Pixel 7", "google")
        assertTrue(message.contains("v0.4.0 / BUILD 34"))
        assertTrue(message.contains("系统安装界面已返回"))
        assertTrue(message.contains("再次打开安装"))
        assertTrue(message.contains("adb"))
        assertFalse(message.contains("DOSMONO"))
        assertFalse(message.contains("hyst_allow_install_apps"))
    }

    @Test
    fun dosmonoDeviceGetsWhitelistRootCauseAndOemAction() {
        val message = OtaInstallGuidance.incompleteMessage("0.4.0", 34, "DOSMONO", "DOSMONO_T2", "DOSMONO")
        assertTrue(message.contains("v0.4.0 / BUILD 34"))
        assertTrue(message.contains("检测到 DOSMONO 设备"))
        assertTrue(message.contains("hyst_install_app_white_list_enable=true"))
        assertTrue(message.contains("hyst_allow_install_apps"))
        assertTrue(message.contains("com.dosmono.moui"))
        assertTrue(message.contains("com.dosmono.upgrade"))
        assertTrue(message.contains("com.ucloudlink.uservice"))
        assertTrue(message.contains("com.f300.aiptt"))
        assertTrue(message.contains("OEM"))
        assertTrue(message.contains("adb"))
    }

    @Test
    fun vendorIdentityDetectionIsCaseInsensitive() {
        assertTrue(OtaInstallGuidance.isDosmono("Dosmono", "demo", ""))
        assertTrue(OtaInstallGuidance.isDosmono("", "hyst-phone", ""))
        assertTrue(OtaInstallGuidance.isDosmono("", "", "Dosmono"))
        assertFalse(OtaInstallGuidance.isDosmono("Google", "Pixel 7", "google"))
        assertFalse(OtaInstallGuidance.isDosmono("", "", ""))
    }
}
