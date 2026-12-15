package com.f300.aiptt

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.min
import kotlin.math.sqrt

/** Lightweight RMS history for the recording overlay; no animation or audio framework dependency. */
class WaveformView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val targets = FloatArray(BAR_COUNT)
    private val rendered = FloatArray(BAR_COUNT)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun pushLevel(rms: Float) {
        System.arraycopy(targets, 1, targets, 0, targets.lastIndex)
        val normalized = ((rms - 0.012f) / 0.16f).coerceIn(0f, 1f)
        targets[targets.lastIndex] = sqrt(normalized)
        invalidate()
    }

    fun reset() {
        targets.fill(0f)
        rendered.fill(0f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return
        val centerY = height / 2f
        val usableWidth = width.toFloat()
        val slot = usableWidth / BAR_COUNT
        val maxHalfHeight = height * 0.43f
        val minHalfHeight = height * 0.025f
        var animating = false

        paint.strokeWidth = 1f
        paint.color = Color.parseColor("#29433B")
        paint.alpha = 255
        canvas.drawLine(0f, centerY, width.toFloat(), centerY, paint)

        paint.strokeWidth = (slot * 0.46f).coerceIn(2f, 12f)
        for (index in targets.indices) {
            val difference = targets[index] - rendered[index]
            if (kotlin.math.abs(difference) > 0.003f) {
                rendered[index] += difference * 0.38f
                animating = true
            } else {
                rendered[index] = targets[index]
            }
            val halfHeight = min(
                maxHalfHeight,
                minHalfHeight + rendered[index] * (maxHalfHeight - minHalfHeight)
            )
            val x = slot * (index + 0.5f)
            paint.color = Color.parseColor("#70E1BC")
            paint.alpha = 85 + (170f * (index + 1f) / BAR_COUNT).toInt()
            canvas.drawLine(x, centerY - halfHeight, x, centerY + halfHeight, paint)
        }
        if (animating) postInvalidateOnAnimation()
    }

    companion object {
        private const val BAR_COUNT = 44
    }
}
