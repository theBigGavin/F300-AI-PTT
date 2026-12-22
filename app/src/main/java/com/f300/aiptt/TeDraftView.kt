package com.f300.aiptt

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.widget.ScrollView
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

/**
 * Capped-height vertical ScrollView for the draft. It lets the draft grow line by line up to
 * [maxHeightPx], then scrolls with a permanently visible thumb (the TextView-only attempt relied on
 * fading framework scrollbars that never became visible on the F300, so text beyond four lines
 * looked truncated).
 */
internal class TeDraftScrollView(
    context: Context,
    private val thumbColor: Int,
    private val trackColor: Int,
) : ScrollView(context) {
    var maxHeightPx: Int = Int.MAX_VALUE
    private val density = resources.displayMetrics.density
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun px(dp: Int): Int = (dp * density).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val capped = if (maxHeightPx in 1 until Int.MAX_VALUE) {
            MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
        } else {
            heightMeasureSpec
        }
        super.onMeasure(widthMeasureSpec, capped)
    }

    /**
     * Persistent, clearly visible scrollbar drawn over the right padding while the draft exceeds
     * the viewport: a soft track plus a bright teal thumb sized/positioned from content/scrollY.
     * The framework scrollbar was too thin/faint on this ROM and could look absent.
     */
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val child = getChildAt(0) ?: return
        val viewport = height - paddingTop - paddingBottom
        val content = child.height
        if (viewport <= 0 || content <= viewport) return
        val trackWidth = px(4)
        val inset = px(3)
        val verticalInset = px(4)
        val left = (width - inset - trackWidth).toFloat()
        val top = (paddingTop + verticalInset).toFloat()
        val bottom = (height - paddingBottom - verticalInset).toFloat()
        val trackHeight = bottom - top
        if (trackHeight <= 0f) return
        val thumbHeight = maxOf(px(18).toFloat(), trackHeight * viewport / content).coerceAtMost(trackHeight)
        val maxScroll = (content - viewport).coerceAtLeast(1)
        val thumbTop = top + (trackHeight - thumbHeight) * scrollY.coerceIn(0, maxScroll) / maxScroll
        val radius = trackWidth / 2f
        // ScrollView translates the canvas/clip into scrolled content coordinates before
        // dispatchDraw, so add scrollY back to pin the bar to the visible viewport edge.
        val yOffset = scrollY.toFloat()
        barPaint.color = trackColor
        canvas.drawRoundRect(left, top + yOffset, left + trackWidth, bottom + yOffset, radius, radius, barPaint)
        barPaint.color = thumbColor
        canvas.drawRoundRect(left, thumbTop + yOffset, left + trackWidth, thumbTop + thumbHeight + yOffset, radius, radius, barPaint)
    }
}
