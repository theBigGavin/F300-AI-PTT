package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateStartFailureTest {
    @Test
    fun signatureRefusalIsExplainedWithoutVendorWhitelistMisguidance() {
        val detail = UpdateStartFailure.detail("更新包签名与当前应用不一致")
        assertTrue(detail.startsWith("已拒绝安装：更新包签名与当前应用不一致。"))
        assertTrue(detail.contains("重新检查"))
        assertTrue(detail.contains("签名"))
        assertFalse(detail.contains("系统安装未完成"))
        assertFalse(detail.contains("白名单"))
        assertEquals("更新包无法安装", UpdateStartFailure.TITLE)
        assertEquals("重新检查", UpdateStartFailure.BUTTON)
    }

    @Test
    fun emptyOrMultilineReasonFallsBackToSafeGenericCopy() {
        assertTrue(UpdateStartFailure.detail("").startsWith("已拒绝安装：设备所有者静默安装未能启动。"))
        val detail = UpdateStartFailure.detail("line1\nline2\r\n" + "x".repeat(300))
        assertFalse(detail.contains("\nline2"))
        assertFalse(detail.contains("\r"))
        assertTrue(detail.length < 220)
    }
}
