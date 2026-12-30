package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R201: segmented OTA geometry, continuation offsets and strict Content-Range checks. */
class UpdateSegmentPlanTest {
    @Test fun eightSegmentsCoverExactApkWithoutGapsOrOverlap() {
        val size = 297_450_527L
        val ranges = UpdateSegmentPlan.ranges(size)
        assertEquals(8, ranges.size)
        assertEquals(0L, ranges.first().start)
        assertEquals(size, ranges.sumOf { it.length })
        for (i in ranges.indices) {
            if (i > 0) assertEquals(ranges[i - 1].start + ranges[i - 1].length, ranges[i].start)
            assertEquals(i, ranges[i].index)
            assertTrue(ranges[i].length > 0)
        }
        val again = UpdateSegmentPlan.ranges(size)
        assertEquals(ranges, again)
    }

    @Test fun tinyOrInvalidSizesAreBounded() {
        assertEquals(listOf(UpdateSegment(0, 0, 1)), UpdateSegmentPlan.ranges(1))
        assertEquals((0L..2L).map { UpdateSegment(it.toInt(), it, 1) }, UpdateSegmentPlan.ranges(3))
        assertTrue(UpdateSegmentPlan.ranges(0).isEmpty())
        assertTrue(UpdateSegmentPlan.ranges(10, 0).isEmpty())
    }

    @Test fun resumeRequestMustMatchExactInclusiveTailAndTotal() {
        val total = 297_450_527L
        val seg = UpdateSegmentPlan.ranges(total)[3]
        val from = seg.start + 5_300_000L
        val to = seg.start + seg.length - 1L
        assertTrue(UpdateSegmentPlan.matches("bytes $from-$to/$total", from, to, total))
        assertTrue(UpdateSegmentPlan.matches("bytes $from-$to/*", from, to, total))
        assertFalse(UpdateSegmentPlan.matches("bytes $from-$to/${total + 1}", from, to, total))
        assertFalse(UpdateSegmentPlan.matches("bytes ${from + 1}-$to/$total", from, to, total))
        assertFalse(UpdateSegmentPlan.matches("bytes $from-${to - 1}/$total", from, to, total))
        assertFalse(UpdateSegmentPlan.matches("bytes */$total", from, to, total))
        assertFalse(UpdateSegmentPlan.matches(null, from, to, total))
    }
}
