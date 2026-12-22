package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateInstallResultTest {
    @Test
    fun mapsPackageInstallerStatusesToSilentInstallPhases() {
        assertEquals(UpdateInstallPhase.SUCCEEDED, UpdateInstallResult.phaseFor(UpdateInstallResult.STATUS_SUCCESS))
        assertEquals(UpdateInstallPhase.PENDING_USER_ACTION, UpdateInstallResult.phaseFor(UpdateInstallResult.STATUS_PENDING_USER_ACTION))
        listOf(1, 2, 3, 4, 5, 6, 7, 8, 99).forEach { code ->
            assertEquals("status $code", UpdateInstallPhase.FAILED, UpdateInstallResult.phaseFor(code))
        }
    }

    @Test
    fun describesFailuresWithStableFriendlyReasonsAndRawDetail() {
        assertTrue(UpdateInstallResult.describe(UpdateInstallResult.STATUS_FAILURE_BLOCKED, "INSTALL_FAILED_BLOCKED").startsWith("安装被系统策略阻止"))
        assertTrue(UpdateInstallResult.describe(UpdateInstallResult.STATUS_FAILURE_INVALID, "code is missing").startsWith("安装包无效：code is missing"))
        assertTrue(UpdateInstallResult.describe(UpdateInstallResult.STATUS_FAILURE_STORAGE, null).startsWith("存储空间不足"))
        assertTrue(UpdateInstallResult.describe(UpdateInstallResult.STATUS_FAILURE_CONFLICT, "").startsWith("安装冲突"))
        assertTrue(UpdateInstallResult.describe(42, null).contains("状态码 42"))
        assertTrue(UpdateInstallResult.describe(-1, null).contains("设备所有者静默安装"))
        assertTrue(UpdateInstallResult.describe(0, null).contains("成功"))
    }

    @Test
    fun rawSystemDetailIsSanitisedBoundedAndNotEchoedAsMarkup() {
        val message = "line1\nline2\r\t" + "x".repeat(400)
        val description = UpdateInstallResult.describe(UpdateInstallResult.STATUS_FAILURE, message)
        assertFalse("newlines must be flattened", description.contains('\n'))
        assertFalse("carriage returns must be flattened", description.contains('\r'))
        assertTrue("detail must be bounded", description.length < 230)
        assertTrue(description.startsWith("系统安装失败：line1 line2"))
    }

    @Test
    fun recordCarriesVersionAndResultForTheSettingsPoll() {
        val record = UpdateInstallRecord(statusCode = 0, message = "INSTALL_SUCCEEDED", versionName = "0.4.1", versionCode = 36, atMs = 123L)
        assertEquals(UpdateInstallPhase.SUCCEEDED, UpdateInstallResult.phaseFor(record.statusCode))
        assertEquals(36, record.versionCode)
        assertEquals("0.4.1", record.versionName)
    }
}
