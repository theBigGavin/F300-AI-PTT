package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateInstallNoticeTest {
    @Test
    fun realPackageInstallerFailureBecomesVisibleOnNextSettingsOpen() {
        val record = UpdateInstallRecord(
            statusCode = 7, // PackageInstaller.STATUS_FAILURE_INCOMPATIBLE
            message = "INSTALL_FAILED_MISSING_SHARED_LIBRARY: Package com.f300.aiptt requires unavailable shared library com.f300.ota.missinglib.drill; failing!",
            versionName = "0.4.2-ota-missinglib",
            versionCode = 39,
            atMs = 123L,
        )
        val notice = UpdateInstallNotice.forPersisted(record)
        assertNotNull(notice)
        assertEquals("后台安装未完成", notice!!.title)
        assertTrue(notice.detail.startsWith("更新包与当前系统不兼容：INSTALL_FAILED_MISSING_SHARED_LIBRARY"))
        assertTrue(notice.detail.contains("com.f300.ota.missinglib.drill"))
        assertTrue(notice.detail.contains("重新检查"))
        assertTrue(notice.detail.contains("更新包仍保存在本机"))
        assertEquals("重新检查", notice.button)
    }

    @Test
    fun pendingUserActionGetsConfirmationGuidance() {
        val notice = UpdateInstallNotice.forPersisted(
            UpdateInstallRecord(-1, "", "0.4.2", 39, 1L),
        )!!
        assertEquals("需要确认安装", notice.title)
        assertTrue(notice.detail.contains("系统要求手动确认"))
        assertTrue(notice.detail.contains("0.4.2"))
        assertTrue(notice.detail.contains("39"))
        assertEquals("重新检查", notice.button)
    }

    @Test
    fun successfulOrMissingRecordsDoNotShowAFailureNotice() {
        assertNull(UpdateInstallNotice.forPersisted(null))
        assertNull(UpdateInstallNotice.forPersisted(UpdateInstallRecord(0, "", "0.4.1", 38, 1L)))
    }

    @Test
    fun otherFailureStatusesKeepFriendlyMappingAndRawDetail() {
        val blocked = UpdateInstallNotice.forPersisted(UpdateInstallRecord(2, "INSTALL_FAILED_BLOCKED", "0.4.2", 39, 1L))!!
        assertEquals("后台安装未完成", blocked.title)
        assertTrue(blocked.detail.startsWith("安装被系统策略阻止：INSTALL_FAILED_BLOCKED"))
        assertFalse(blocked.detail.contains("安装成功"))
    }
}
