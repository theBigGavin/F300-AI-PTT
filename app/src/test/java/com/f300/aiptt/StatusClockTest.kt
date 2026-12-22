package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.TimeZone

class StatusClockTest {
    @Test
    fun formatsUtcAsTwentyFourHourClock() {
        assertEquals("22:13", StatusClock.format(1_700_000_000_000L, TimeZone.getTimeZone("UTC")))
    }

    @Test
    fun usesTheDeviceLocalTimeZone() {
        assertEquals("06:13", StatusClock.format(1_700_000_000_000L, TimeZone.getTimeZone("Asia/Shanghai")))
    }

    @Test
    fun showsMidnightAsZeroZeroNotTwelve() {
        // 2023-11-14T16:00:00Z == 2023-11-15 00:00 Asia/Shanghai
        assertEquals("00:00", StatusClock.format(1_700_000_000_000L - 6 * 3_600_000L - 13 * 60_000L - 20_000L, TimeZone.getTimeZone("Asia/Shanghai")))
    }
}
