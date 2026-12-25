package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round 131: pure timing/copy policy for the persisted silent-install marker that lets Settings
 * resume waiting after activity destruction and still enforce the 90-second timeout.
 */
class UpdateInstallInFlightTest {
    @Test
    fun timeoutIsStrictlyAfterNinetySeconds() {
        val start = 1_798_000_000_000L
        assertEquals(90_000L, UpdateInstallInFlight.TIMEOUT_MS)
        assertFalse("just started", UpdateInstallInFlight.isTimedOut(start, start))
        assertFalse("at 89.999 s the window is still open", UpdateInstallInFlight.isTimedOut(start, start + 89_999L))
        assertFalse("exactly 90 s is not yet timed out (same strict > as the old poll)", UpdateInstallInFlight.isTimedOut(start, start + 90_000L))
        assertTrue("90 s + 1 ms with no result triggers the timeout", UpdateInstallInFlight.isTimedOut(start, start + 90_001L))
        assertTrue("reopening Settings much later still reports the timeout", UpdateInstallInFlight.isTimedOut(start, start + 600_000L))
        assertFalse("a missing marker never times out", UpdateInstallInFlight.isTimedOut(0L, start + 600_000L))
        assertFalse("negative/garbage timestamps are ignored", UpdateInstallInFlight.isTimedOut(-5L, start + 100_000L))
    }

    @Test
    fun remainingMsCountsDownAndNeverGoesNegative() {
        val start = 5_000_000L
        assertEquals(90_000L, UpdateInstallInFlight.remainingMs(start, start))
        assertEquals(60_000L, UpdateInstallInFlight.remainingMs(start, start + 30_000L))
        assertEquals(1L, UpdateInstallInFlight.remainingMs(start, start + 89_999L))
        assertEquals(0L, UpdateInstallInFlight.remainingMs(start, start + 90_000L))
        assertEquals(0L, UpdateInstallInFlight.remainingMs(start, start + 200_000L))
        assertEquals(0L, UpdateInstallInFlight.remainingMs(0L, start))
    }

    @Test
    fun timeoutCopyKeepsTheExistingNinetySecondGuidanceAndRetryButton() {
        assertEquals("后台安装未完成", UpdateInstallInFlight.TITLE_TIMEOUT)
        assertEquals("后台安装等待超时（90 秒）；更新包仍保存在本机，可点右侧按钮重新尝试。", UpdateInstallInFlight.DETAIL_TIMEOUT)
        assertEquals("再次尝试", UpdateInstallInFlight.BUTTON_TIMEOUT)
        assertEquals("正在后台安装更新…", UpdateInstallInFlight.TITLE_INSTALLING)
        assertEquals("正在安装…", UpdateInstallInFlight.BUTTON_INSTALLING)
    }

    @Test
    fun resumedInstallingCopyCarriesTargetVersionAndReassuresAboutData() {
        val detail = UpdateInstallInFlight.installingDetail("0.4.2-self-test", 39)
        assertTrue(detail.contains("静默安装 v0.4.2-self-test（BUILD 39）"))
        assertTrue(detail.contains("本机数据"))
        assertTrue(detail.contains("请保持电量充足、不要断电"))
        // Same copy for a fresh install and a resumed marker; blank names fall back safely.
        assertTrue(UpdateInstallInFlight.installingDetail("  ", 38).contains("v更新包（BUILD 38）"))
    }

    @Test
    fun markerCarriesStartTimeAndTargetVersionOnly() {
        val marker = SilentInstallMarker(startedAtWallMs = 1_798_000_000_000L, versionName = "0.4.2-self-test", versionCode = 39)
        assertEquals(1_798_000_000_000L, marker.startedAtWallMs)
        assertEquals("0.4.2-self-test", marker.versionName)
        assertEquals(39, marker.versionCode)
        assertTrue(UpdateInstallInFlight.isTimedOut(marker.startedAtWallMs, marker.startedAtWallMs + 90_001L))
    }

    @Test
    fun markerTargetingThisOrAnOlderBuildIsStaleAfterASuccessfulRestart() {
        // Real 38->39 Device Owner install: after the app restarts on 39 the marker still says 39.
        assertTrue(UpdateInstallInFlight.isAlreadyInstalled(markerVersionCode = 39, currentVersionCode = 39))
        // A later build also proves the targeted install happened (e.g. a subsequent update).
        assertTrue(UpdateInstallInFlight.isAlreadyInstalled(markerVersionCode = 38, currentVersionCode = 39))
        // Same-version marker (injected fault path / reinstall) is stale too.
        assertTrue(UpdateInstallInFlight.isAlreadyInstalled(markerVersionCode = 38, currentVersionCode = 38))
    }

    @Test
    fun markerTargetingAFutureBuildStillNeedsTheNormalWaitAndTimeoutPath() {
        assertFalse(UpdateInstallInFlight.isAlreadyInstalled(markerVersionCode = 39, currentVersionCode = 38))
        assertFalse(UpdateInstallInFlight.isAlreadyInstalled(markerVersionCode = 40, currentVersionCode = 38))
        // Missing/corrupt target must not be treated as installed; timeout still clears it.
        assertFalse(UpdateInstallInFlight.isAlreadyInstalled(markerVersionCode = 0, currentVersionCode = 38))
        assertFalse(UpdateInstallInFlight.isAlreadyInstalled(markerVersionCode = -1, currentVersionCode = 38))
    }
}
