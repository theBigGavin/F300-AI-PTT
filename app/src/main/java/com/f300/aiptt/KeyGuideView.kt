package com.f300.aiptt

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

/** The physical layout is shared by the illustration and its layout contract test. */
object F300PhysicalKeys {
    enum class Side { TOP, LEFT, RIGHT }

    data class Key(
        val number: Int,
        val label: String,
        val side: Side,
        val verticalPosition: Float,
        val height: Float,
    )

    val keys = listOf(
        Key(1, "电源", Side.TOP, 0f, 0f),
        Key(2, "PTT", Side.LEFT, 0.25f, 0.09f),
        Key(3, "A", Side.LEFT, 0.45f, 0.14f),
        Key(4, "B", Side.LEFT, 0.66f, 0.10f),
        Key(5, "音量＋", Side.RIGHT, 0.25f, 0.10f),
        Key(6, "音量－", Side.RIGHT, 0.43f, 0.15f),
    )
}

/** Front view verified against the DOSMONO T2 manual's five-view hardware diagram. */
internal class KeyGuideView(context: Context, private val palette: ThemePalette) : View(context) {
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return
        val density = resources.displayMetrics.density
        val bodyWidth = 106f * density
        val bodyTop = 43f * density
        val bodyBottom = height - 26f * density
        val bodyHeight = bodyBottom - bodyTop
        val centerX = width / 2f
        val phone = RectF(centerX - bodyWidth / 2f, bodyTop, centerX + bodyWidth / 2f, bodyBottom)

        // F300 has a flat top and a generously rounded chin.
        fillPaint.color = palette.surface
        canvas.drawRoundRect(phone, AppShape.EXTRA_LARGE * density, AppShape.EXTRA_LARGE * density, fillPaint)
        linePaint.color = palette.outline
        linePaint.strokeWidth = 1.2f * density
        canvas.drawRoundRect(phone, AppShape.EXTRA_LARGE * density, AppShape.EXTRA_LARGE * density, linePaint)

        val screen = RectF(
            phone.left + 7 * density,
            phone.top + 21 * density,
            phone.right - 7 * density,
            phone.bottom - 31 * density,
        )
        fillPaint.color = palette.background
        canvas.drawRoundRect(screen, AppShape.SMALL * density, AppShape.SMALL * density, fillPaint)
        linePaint.color = palette.divider
        canvas.drawLine(phone.left + 31 * density, phone.top + 10 * density, phone.right - 31 * density, phone.top + 10 * density, linePaint)

        F300PhysicalKeys.keys.forEach { key ->
            when (key.side) {
                F300PhysicalKeys.Side.TOP -> drawPowerKey(canvas, phone, key)
                F300PhysicalKeys.Side.LEFT -> drawSideKey(canvas, phone, bodyHeight, key, true)
                F300PhysicalKeys.Side.RIGHT -> drawSideKey(canvas, phone, bodyHeight, key, false)
            }
        }

        textPaint.color = palette.secondaryText
        textPaint.textSize = 11 * resources.displayMetrics.scaledDensity
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("正面朝向自己", centerX, height - 10 * density, textPaint)
    }

    private fun drawPowerKey(canvas: Canvas, phone: RectF, key: F300PhysicalKeys.Key) {
        val density = resources.displayMetrics.density
        val centerX = phone.centerX()
        val button = RectF(
            centerX - 16 * density,
            phone.top - 3 * density,
            centerX + 16 * density,
            phone.top + 3 * density,
        )
        fillPaint.color = palette.outline
        canvas.drawRoundRect(button, AppShape.EXTRA_SMALL * density, AppShape.EXTRA_SMALL * density, fillPaint)
        drawCallout(canvas, key, button.centerX(), phone.top - 3 * density, centerX, 17 * density, true)
    }

    private fun drawSideKey(
        canvas: Canvas,
        phone: RectF,
        bodyHeight: Float,
        key: F300PhysicalKeys.Key,
        left: Boolean,
    ) {
        val density = resources.displayMetrics.density
        val centerY = phone.top + bodyHeight * key.verticalPosition
        val halfHeight = bodyHeight * key.height / 2f
        val edge = if (left) phone.left else phone.right
        val button = RectF(
            edge - if (left) 4 * density else 1 * density,
            centerY - halfHeight,
            edge + if (left) 1 * density else 4 * density,
            centerY + halfHeight,
        )
        val active = key.label == "PTT" || key.label == "A" || key.label == "B"
        fillPaint.color = if (active) palette.accent else palette.outline
        canvas.drawRoundRect(button, AppShape.EXTRA_SMALL * density, AppShape.EXTRA_SMALL * density, fillPaint)

        val labelX = if (left) phone.left - 32 * density else phone.right + 32 * density
        val elbowX = if (left) phone.left - 24 * density else phone.right + 24 * density
        val startX = if (left) button.left else button.right
        linePaint.color = if (active) palette.accent else palette.outline
        linePaint.strokeWidth = 1.2f * density
        canvas.drawLine(startX, centerY, elbowX, centerY, linePaint)

        textPaint.textAlign = if (left) Paint.Align.RIGHT else Paint.Align.LEFT
        textPaint.textSize = 15 * resources.displayMetrics.scaledDensity
        textPaint.color = if (active) palette.primaryText else palette.secondaryText
        canvas.drawText("${key.number}  ${key.label}", labelX, centerY + 5 * density, textPaint)
    }

    private fun drawCallout(
        canvas: Canvas,
        key: F300PhysicalKeys.Key,
        startX: Float,
        startY: Float,
        textX: Float,
        textY: Float,
        centered: Boolean,
    ) {
        val density = resources.displayMetrics.density
        linePaint.color = palette.outline
        linePaint.strokeWidth = 1.2f * density
        canvas.drawLine(startX, startY, startX, textY + 5 * density, linePaint)
        textPaint.textAlign = if (centered) Paint.Align.CENTER else Paint.Align.LEFT
        textPaint.textSize = 14 * resources.displayMetrics.scaledDensity
        textPaint.color = palette.secondaryText
        canvas.drawText("${key.number}  ${key.label}", textX, textY, textPaint)
    }
}
