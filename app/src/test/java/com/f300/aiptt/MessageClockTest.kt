package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.TimeZone

class MessageClockTest {
    private val messageAt = 1_700_000_000_000L // 2023-11-14 22:13:20 UTC = 2023-11-15 06:13:20 Asia/Shanghai
    private val shanghai = TimeZone.getTimeZone("Asia/Shanghai")
    private val utc = TimeZone.getTimeZone("UTC")

    @Test
    fun sameLocalDayShowsHourAndMinuteOnly() {
        val sameDayNoon = messageAt + 6 * 3_600_000L // 2023-11-15 12:13:20 +0800
        assertEquals("06:13", MessageClock.format(messageAt, sameDayNoon, shanghai))
        assertEquals("22:13", MessageClock.format(messageAt, messageAt + 30 * 60_000L, utc))
    }

    @Test
    fun otherDayIncludesMonthAndDay() {
        val nextDay = messageAt + 24 * 3_600_000L
        assertEquals("11-15 06:13", MessageClock.format(messageAt, nextDay, shanghai))
        assertEquals("11-14 22:13", MessageClock.format(messageAt, messageAt + 24 * 3_600_000L, utc))
    }

    @Test
    fun usesLocalDayBoundaryNotUtc() {
        // 2023-11-15 01:00 UTC is 2023-11-15 09:00 in Shanghai: the UTC day differs, Shanghai day matches.
        val now = messageAt + 2 * 3_600_000L + 47 * 60_000L // 01:00 UTC next day / 09:00 +0800 same day
        assertEquals("06:13", MessageClock.format(messageAt, now, shanghai))
        assertEquals("11-14 22:13", MessageClock.format(messageAt, now, utc))
    }

    @Test
    fun unknownOrInvalidTimestampRendersEmpty() {
        assertEquals("", MessageClock.format(0L, messageAt, shanghai))
        assertEquals("", MessageClock.format(-1L, messageAt, shanghai))
    }

    @Test
    fun midnightDisplaysAsZeroZeroNotTwelve() {
        // 2023-11-14 16:00:00 UTC = 2023-11-15 00:00 +0800
        val midnight = 1_700_000_000_000L - 6 * 3_600_000L - 13 * 60_000L - 20_000L
        assertEquals("00:00", MessageClock.format(midnight, midnight + 60_000L, shanghai))
    }
}
