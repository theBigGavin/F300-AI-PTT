package com.f300.aiptt

import kotlin.math.roundToInt

/**
 * R164: pure zoom/rotation state for the in-app attachment preview. Gesture/matrix code supplies
 * pixel offsets; this class owns bounded zoom, quarter-turn rotation, and simple testable controls.
 */
internal data class TeImageTransformState(
    val zoom: Float = MIN_ZOOM,
    val rotationDegrees: Int = 0,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    val zoomPercent: Int get() = (zoom * 100f).roundToInt()
    val canZoomIn: Boolean get() = zoom < MAX_ZOOM - ZOOM_EPSILON
    val canZoomOut: Boolean get() = zoom > MIN_ZOOM + ZOOM_EPSILON
    val canPan: Boolean get() = zoom > MIN_ZOOM + ZOOM_EPSILON || rotationDegrees % 360 != 0
    val isDefaultTransform: Boolean get() = !canZoomOut && rotationDegrees % 360 == 0

    fun zoomBy(factor: Float): TeImageTransformState {
        if (!factor.isFinite() || factor <= 0f) return this
        val next = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val rounded = (next * 100f).roundToInt() / 100f
        val normalized = rounded.coerceIn(MIN_ZOOM, MAX_ZOOM)
        return copy(
            zoom = normalized,
            offsetX = if (normalized <= MIN_ZOOM + ZOOM_EPSILON) 0f else offsetX,
            offsetY = if (normalized <= MIN_ZOOM + ZOOM_EPSILON) 0f else offsetY,
        )
    }

    fun zoomIn(): TeImageTransformState = zoomBy(ZOOM_STEP)
    fun zoomOut(): TeImageTransformState = zoomBy(1f / ZOOM_STEP)

    /** Quarter-turn clockwise. Pan resets so a rotated picture is always centered first. */
    fun rotateClockwise(): TeImageTransformState = copy(
        rotationDegrees = (rotationDegrees + 90) % 360,
        offsetX = 0f,
        offsetY = 0f,
    )

    fun panBy(dx: Float, dy: Float): TeImageTransformState =
        if (canPan) copy(offsetX = offsetX + dx, offsetY = offsetY + dy) else this

    fun toggleDoubleTap(): TeImageTransformState =
        if (canZoomOut) copy(zoom = MIN_ZOOM, offsetX = 0f, offsetY = 0f) else copy(zoom = DOUBLE_TAP_ZOOM, offsetX = 0f, offsetY = 0f)

    fun reset(): TeImageTransformState = TeImageTransformState()

    companion object {
        const val MIN_ZOOM = 1f
        const val MAX_ZOOM = 6f
        const val ZOOM_STEP = 1.25f
        const val DOUBLE_TAP_ZOOM = 2.5f
        private const val ZOOM_EPSILON = 0.0001f
    }
}
