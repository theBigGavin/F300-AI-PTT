package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManifestUrlTest {
    @Test
    fun blankUrlAsksForConfiguration() {
        val error = updateManifestUrlError("   ")
        assertNotNull(error)
        assertTrue(error!!.startsWith("尚未配置更新地址"))
        assertTrue(updateManifestUrlError("").orEmpty().startsWith("尚未配置更新地址"))
    }

    @Test
    fun plainNonLoopbackHttpGetsFriendlyHttpsGuidanceNotPlatformCleartextError() {
        for (url in listOf(
            "http://example.com/update-manifest.json",
            "http://192.168.1.10/update.json",
            "http://127.0.0.1.evil.example/update.json",
            "http://127.0.0.1@evil.example/update.json",
        )) {
            val error = updateManifestUrlError(url)
            assertEquals("unexpected error for $url", "更新地址必须使用 HTTPS（本机回环测试可用 HTTP）", error)
            assertTrue("must not leak platform exception text for $url", error?.contains("Cleartext") != true)
        }
    }

    @Test
    fun unsupportedSchemesAndMalformedUrlsAreRejectedWithTheSameGuidance() {
        for (url in listOf("ftp://updates.example.com/update.json", "file:///sdcard/update.json", "not a url", "https://", "//example.com/update.json")) {
            assertEquals("unexpected error for $url", "更新地址必须使用 HTTPS（本机回环测试可用 HTTP）", updateManifestUrlError(url))
        }
    }

    @Test
    fun httpsAndExplicitLoopbackHttpAreAccepted() {
        for (url in listOf(
            "https://updates.example.com/update-manifest.json",
            "HTTPS://updates.example.com/update-manifest.json",
            "http://127.0.0.1:18080/update-manifest.json",
            "http://localhost:18080/update-manifest.json",
            "http://[::1]:18080/update-manifest.json",
        )) {
            assertNull("expected accepted URL: $url", updateManifestUrlError(url))
        }
        assertNull(updateManifestUrlError("  https://updates.example.com/update-manifest.json  "))
    }
}
