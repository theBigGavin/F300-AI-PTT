package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateDownloadPlanTest {
    @Test
    fun freshDownloadsAndServersIgnoringRangeRestartFromZero() {
        assertEquals(DownloadAction.START_FRESH, UpdateDownloadPlan.actionFor(0L, 1000L, 200, null))
        assertEquals(DownloadAction.START_FRESH, UpdateDownloadPlan.actionFor(-1L, 1000L, 200, null))
        assertEquals(DownloadAction.START_FRESH, UpdateDownloadPlan.actionFor(1000L, 1000L, 200, null))
        assertEquals(DownloadAction.START_FRESH, UpdateDownloadPlan.actionFor(1001L, 1000L, 200, null))
        assertEquals(DownloadAction.START_FRESH, UpdateDownloadPlan.actionFor(500L, 1000L, 200, null))
        // A 206 without a usable partial is never appended.
        assertEquals(DownloadAction.RESTART_FRESH, UpdateDownloadPlan.actionFor(0L, 1000L, 206, "bytes 0-999/1000"))
    }

    @Test
    fun matching206ContentRangeResumesAtTheExistingOffset() {
        assertEquals(DownloadAction.RESUME, UpdateDownloadPlan.actionFor(500L, 1000L, 206, "bytes 500-999/1000"))
        assertEquals(DownloadAction.RESUME, UpdateDownloadPlan.actionFor(500L, 1000L, 206, "  bytes 500-999/1000  "))
        // Unknown total in Content-Range is accepted only when start and end match the signed size.
        assertEquals(DownloadAction.RESUME, UpdateDownloadPlan.actionFor(500L, 1000L, 206, "bytes 500-999/*"))
    }

    @Test
    fun mismatchedOrMalformedContentRangeDiscardsPartial() {
        for (range in listOf(
            null,
            "",
            "bytes 0-999/1000",
            "bytes 499-999/1000",
            "bytes 500-998/1000",
            "bytes 500-999/999",
            "bytes 500-999/1001",
            "bytes */1000",
            "items 500-999/1000",
        )) {
            assertEquals("range=$range", DownloadAction.RESTART_FRESH, UpdateDownloadPlan.actionFor(500L, 1000L, 206, range))
        }
        assertEquals(DownloadAction.RESTART_FRESH, UpdateDownloadPlan.actionFor(500L, 1000L, 416, "bytes */1000"))
        assertEquals(DownloadAction.RESTART_FRESH, UpdateDownloadPlan.actionFor(500L, 1000L, 500, null))
    }

    @Test
    fun freeSpacePrecheckRequiresApkPlusMargin() {
        val apk = 297_268_231L
        assertNull(UpdateDownloadPlan.freeSpaceError(apk + UpdateDownloadPlan.SPACE_MARGIN_BYTES, apk))
        assertNull(UpdateDownloadPlan.freeSpaceError(apk + UpdateDownloadPlan.SPACE_MARGIN_BYTES + 123L, apk))
        assertNull(UpdateDownloadPlan.freeSpaceError(0L, 0L))
        val error = UpdateDownloadPlan.freeSpaceError(apk + UpdateDownloadPlan.SPACE_MARGIN_BYTES - 1L, apk)
        assertTrue(error!!.startsWith("存储空间不足：需要约 "))
        assertTrue(error.contains("当前可用"))
        assertTrue(error.contains("请清理空间后重试"))
        // 283.5 MB APK + 8 MB margin => 292 MB rounded up.
        assertTrue(error.contains("292 MB"))
        val tight = UpdateDownloadPlan.freeSpaceError(280L * 1024L * 1024L, apk)!!
        assertTrue(tight.contains("需要约 292 MB"))
        assertTrue(tight.contains("当前可用 280 MB"))
        assertTrue(UpdateDownloadPlan.freeSpaceError(1L, apk)!!.contains("当前可用 1 MB"))
    }
}
