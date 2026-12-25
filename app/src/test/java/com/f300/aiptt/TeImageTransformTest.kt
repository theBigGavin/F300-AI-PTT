package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R164: pure bounded zoom/rotation state behind the in-app attachment preview. */
class TeImageTransformTest {
    @Test
    fun zoomStartsAtFitAndStepsWithinOneToSixTimes() {
        val initial = TeImageTransformState()
        assertEquals(100, initial.zoomPercent)
        assertFalse(initial.canZoomOut)
        assertTrue(initial.canZoomIn)
        assertTrue(initial.isDefaultTransform)
        assertFalse(initial.canPan)
        val zoomed = initial.zoomIn()
        assertEquals(125, zoomed.zoomPercent)
        assertEquals(1.25f, zoomed.zoom, 0.0001f)
        assertTrue(zoomed.canZoomOut)
        assertFalse(zoomed.isDefaultTransform)
        assertEquals(100, zoomed.zoomOut().zoomPercent)
        assertEquals(1f, zoomed.zoomOut().zoom, 0.0001f)
        var high = initial
        repeat(20) { high = high.zoomIn() }
        assertEquals(600, high.zoomPercent)
        assertEquals(6f, high.zoom, 0.0001f)
        assertFalse(high.canZoomIn)
        assertTrue(high.canZoomOut)
        var low = high
        repeat(30) { low = low.zoomOut() }
        assertEquals(100, low.zoomPercent)
        assertFalse(low.canZoomOut)
    }

    @Test
    fun pinchScaleIsClampedAndInvalidFactorsAreIgnored() {
        val start = TeImageTransformState()
        val pinched = start.zoomBy(1.8f)
        assertEquals(180, pinched.zoomPercent)
        assertEquals(600, pinched.zoomBy(100f).zoomPercent)
        assertEquals(100, pinched.zoomBy(0.001f).zoomPercent)
        assertEquals(pinched, pinched.zoomBy(0f))
        assertEquals(pinched, pinched.zoomBy(-2f))
        assertEquals(pinched, pinched.zoomBy(Float.NaN))
        assertEquals(pinched, pinched.zoomBy(Float.POSITIVE_INFINITY))
        assertEquals(start, start.zoomBy(0.5f))
    }

    @Test
    fun rotationTurnsClockwiseInQuarterStepsAndRecentersPan() {
        val panned = TeImageTransformState(zoom = 2f, offsetX = 44f, offsetY = -19f)
        val first = panned.rotateClockwise()
        assertEquals(90, first.rotationDegrees)
        assertEquals(0f, first.offsetX, 0f)
        assertEquals(0f, first.offsetY, 0f)
        assertEquals(2f, first.zoom, 0f)
        val second = first.rotateClockwise()
        val third = second.rotateClockwise()
        val fourth = third.rotateClockwise()
        assertEquals(180, second.rotationDegrees)
        assertEquals(270, third.rotationDegrees)
        assertEquals(0, fourth.rotationDegrees)
        assertTrue(first.canPan)
        assertFalse(TeImageTransformState().rotateClockwise().canPan.not())
    }

    @Test
    fun doubleTapTogglesZoomAndResetClearsAllTransform() {
        val zoomed = TeImageTransformState().toggleDoubleTap()
        assertEquals(250, zoomed.zoomPercent)
        assertTrue(zoomed.canPan)
        val panned = zoomed.panBy(30f, -12f)
        assertEquals(30f, panned.offsetX, 0f)
        assertEquals(-12f, panned.offsetY, 0f)
        val restored = panned.toggleDoubleTap()
        assertEquals(100, restored.zoomPercent)
        assertEquals(0f, restored.offsetX, 0f)
        assertEquals(0f, restored.offsetY, 0f)
        val rotated = restored.rotateClockwise().zoomIn().panBy(8f, 8f)
        assertEquals(0f, rotated.reset().offsetX, 0f)
        assertEquals(0f, rotated.reset().offsetY, 0f)
        assertEquals(100, rotated.reset().zoomPercent)
        assertEquals(0, rotated.reset().rotationDegrees)
        assertTrue(rotated.reset().isDefaultTransform)
        assertEquals(zoomed, zoomed.panBy(30f, 4f).panBy(-30f, -4f))
    }
}
