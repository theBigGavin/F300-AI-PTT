package com.f300.aiptt

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/** Crisp integer-grid renderer for the 22-icon 1-bit TE icon set (no bitmap/font dependency). */
class TePixelIconView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private val paint = Paint().apply { isAntiAlias = false; style = Paint.Style.FILL }
    private var rows: Array<String> = TeIcons.mic
    private var tint: Int = TeTokens.INK
    var iconName: String = "mic"
        set(value) {
            field = value
            rows = TeIcons.get(value)
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setIcon(name: String, color: Int) {
        tint = color
        iconName = name
    }

    fun setTint(color: Int) {
        tint = color
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desired = (24 * resources.displayMetrics.density).toInt()
        setMeasuredDimension(resolveSize(desired, widthMeasureSpec), resolveSize(desired, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Honour padding: native buttons are 44–46dp but the design's pixel glyph is only 20–24dp.
        val availableWidth = width - paddingLeft - paddingRight
        val availableHeight = height - paddingTop - paddingBottom
        val cell = minOf(availableWidth, availableHeight).toFloat() / TeIcons.SIZE
        if (cell <= 0f) return
        paint.color = tint
        val offsetX = paddingLeft + (availableWidth - cell * TeIcons.SIZE) / 2f
        val offsetY = paddingTop + (availableHeight - cell * TeIcons.SIZE) / 2f
        // Integer pixel snapping keeps hairline runs crisp on F300's 1.275 density.
        val step: Float = if (cell >= 3f) cell.toInt().coerceAtLeast(1).toFloat() else cell
        for (y in rows.indices) {
            val row = rows[y]
            var x = 0
            while (x < row.length) {
                if (row[x] != '#') { x++; continue }
                var end = x
                while (end < row.length && row[end] == '#') end++
                canvas.drawRect(offsetX + x * step, offsetY + y * step, offsetX + end * step, offsetY + (y + 1) * step, paint)
                x = end
            }
        }
    }
}
