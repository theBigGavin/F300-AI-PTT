package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class StatusAndUpdateTest {
    @Test
    fun wifiAndBatteryLevelsAreClampedToDisplayRange() {
        assertEquals(4, StatusLevels.wifiBars(-41))
        assertEquals(4, StatusLevels.wifiBars(-55))
        assertEquals(3, StatusLevels.wifiBars(-56))
        assertEquals(2, StatusLevels.wifiBars(-70))
        assertEquals(1, StatusLevels.wifiBars(-88))
        assertEquals(0, StatusLevels.wifiBars(-89))
        assertEquals(0, StatusLevels.wifiBars(-127))
        assertEquals(100, StatusLevels.batteryPercent(100, 100))
        assertEquals(42, StatusLevels.batteryPercent(42, 100))
        assertEquals(0, StatusLevels.batteryPercent(-1, 100))
        assertEquals(0, StatusLevels.batteryPercent(50, 0))
        assertEquals(100, StatusLevels.batteryPercent(120, 100))
    }

    @Test
    fun agentLinkReflectsConfigurationNetworkAndRealRequestPhase() {
        val real = AppConfig(baseUrl = "https://example.test/v1", apiKey = "k", model = "m")
        AgentLinkTracker.syncConfig(real)
        AgentLinkTracker.markIdle()
        assertEquals(AgentLinkState.OFFLINE, AgentLinkTracker.resolve(real, false))
        assertEquals(AgentLinkState.READY, AgentLinkTracker.resolve(real, true))
        AgentLinkTracker.markConnecting()
        assertEquals(AgentLinkState.CONNECTING, AgentLinkTracker.resolve(real, true))
        assertEquals(AgentLinkState.OFFLINE, AgentLinkTracker.resolve(real, false))
        AgentLinkTracker.markOnline()
        assertEquals(AgentLinkState.ONLINE, AgentLinkTracker.resolve(real, true))
        AgentLinkTracker.markFailed()
        assertEquals(AgentLinkState.FAILED, AgentLinkTracker.resolve(real, true))

        val test = AppConfig(testMode = true)
        AgentLinkTracker.syncConfig(test)
        assertEquals(AgentLinkState.TEST, AgentLinkTracker.resolve(test, false))
        val empty = AppConfig()
        AgentLinkTracker.syncConfig(empty)
        assertEquals(AgentLinkState.UNCONFIGURED, AgentLinkTracker.resolve(empty, true))
        val broken = AppConfig(loadError = "bad config")
        assertEquals(AgentLinkState.UNCONFIGURED, AgentLinkTracker.resolve(broken, true))
    }

    @Test
    fun updateManifestResolvesRelativeApkAndNormalizesFingerprint() {
        val sha = "AB".repeat(32)
        val manifest = UpdateManifestParser.parse(
            """{"versionCode":6,"versionName":"0.2.4","apkUrl":"downloads/app.apk","sha256":"$sha","size":123456,"notes":"修复界面问题"}""",
            "https://updates.example.test/shengtan/update.json",
        )
        assertEquals(6, manifest.versionCode)
        assertEquals("0.2.4", manifest.versionName)
        assertEquals("https://updates.example.test/shengtan/downloads/app.apk", manifest.apkUrl)
        assertEquals(sha.lowercase(), manifest.sha256)
        assertEquals(123456L, manifest.size)
        assertEquals("修复界面问题", manifest.notes)
        val absolute = UpdateManifestParser.parse(
            """{"versionCode":7,"versionName":"0.2.5","apkUrl":"http://192.168.1.2:8080/app.apk","sha256":"${"01".repeat(32)}","size":1}""",
            "http://192.168.1.2:8080/update.json",
        )
        assertEquals("http://192.168.1.2:8080/app.apk", absolute.apkUrl)
    }

    @Test
    fun updateManifestRejectsIncompleteOrUnsafeInput() {
        val valid = """{"versionCode":6,"versionName":"0.2.4","apkUrl":"app.apk","sha256":"${"a".repeat(64)}","size":10}"""
        val manifestUrl = "https://updates.example.test/update.json"
        assertThrows(IOException::class.java) { UpdateManifestParser.parse("not json", manifestUrl) }
        assertThrows(IOException::class.java) { UpdateManifestParser.parse(valid.replace("\"versionCode\":6", "\"versionCode\":0"), manifestUrl) }
        assertThrows(IOException::class.java) { UpdateManifestParser.parse(valid.replace("\"size\":10", "\"size\":0"), manifestUrl) }
        assertThrows(IOException::class.java) { UpdateManifestParser.parse(valid.replace("a".repeat(64), "abc"), manifestUrl) }
        assertThrows(IOException::class.java) { UpdateManifestParser.parse(valid.replace("app.apk", "file:///sdcard/app.apk"), manifestUrl) }
    }
}
