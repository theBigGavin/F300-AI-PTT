package com.f300.aiptt

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

/** Device-specific, accessibility-independent illustration; the overlay also exposes text labels. */
class KeyGuideView(context: Context) : View(context) {
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return
        val density = resources.displayMetrics.density
        val phone = RectF(width * 0.09f, height * 0.04f, width * 0.38f, height * 0.96f)
        fillPaint.color = Color.parseColor("#141E1C")
        canvas.drawRoundRect(phone, 18 * density, 18 * density, fillPaint)
        linePaint.color = Color.parseColor("#506760")
        linePaint.strokeWidth = 1.2f * density
        canvas.drawRoundRect(phone, 18 * density, 18 * density, linePaint)
        canvas.drawLine(
            phone.left + 12 * density,
            phone.top + 12 * density,
            phone.right - 12 * density,
            phone.top + 12 * density,
            linePaint
        )

        val rows = listOf(
            Triple(0.24f, "PTT", "按住说话"),
            Triple(0.48f, "A", "删除文字"),
            Triple(0.72f, "B", "发送草稿"),
        )
        rows.forEachIndexed { index, row ->
            val centerY = height * row.first
            val button = RectF(
                phone.right - 1 * density,
                centerY - 13 * density,
                phone.right + 8 * density,
                centerY + 13 * density
            )
            fillPaint.color = if (index == 0) Color.parseColor("#70E1BC") else Color.parseColor("#29433B")
            canvas.drawRoundRect(button, 4 * density, 4 * density, fillPaint)

            val elbowX = width * 0.46f
            linePaint.color = if (index == 0) Color.parseColor("#70E1BC") else Color.parseColor("#506760")
            linePaint.strokeWidth = 1.4f * density
            canvas.drawLine(button.right, centerY, elbowX, centerY, linePaint)
            canvas.drawCircle(elbowX, centerY, 2 * density, linePaint)

            val textX = width * 0.52f
            textPaint.color = if (index == 0) Color.parseColor("#70E1BC") else Color.parseColor("#F2F7F5")
            textPaint.textSize = 18 * resources.displayMetrics.scaledDensity
            canvas.drawText(row.second, textX, centerY - 1 * density, textPaint)
            textPaint.color = Color.parseColor("#9BAFAA")
            textPaint.textSize = 12 * resources.displayMetrics.scaledDensity
            textPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            canvas.drawText(row.third, textX, centerY + 18 * density, textPaint)
            textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
    }
}
