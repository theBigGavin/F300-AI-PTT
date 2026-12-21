package com.f300.aiptt

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.widget.TextView

/** Draft slot that draws the orange voice caret at the logical composer position. */
internal class TeDraftView(context: Context, palette: TePalette) : TextView(context) {
    var caret: Int = -1
    var anchor: Int = 0
    private val density = resources.displayMetrics.density
    private val caretPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.orangeHi
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val textLayout = layout ?: return
        val index = caret
        if (index < 0 || index > length()) return
        val line = textLayout.getLineForOffset(index)
        val x = totalPaddingLeft + textLayout.getPrimaryHorizontal(index)
        val top = extendedPaddingTop + textLayout.getLineTop(line) + 2f * density
        val bottom = extendedPaddingTop + textLayout.getLineBottom(line) - 2f * density
        canvas.drawRect(x, top, x + 2f * density, bottom, caretPaint)
    }
}
